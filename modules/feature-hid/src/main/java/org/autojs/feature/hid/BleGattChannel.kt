package org.autojs.feature.hid

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Android glue for [BleHidTransport]: scan for the HID peer advertising
 * the NUS service ([BleHidProtocol]), connect as GATT client, enable TX
 * notifications, and expose RX writes as a packet channel.
 *
 * Deliberately NOT done here:
 * - Requesting runtime permissions. BLUETOOTH_SCAN / BLUETOOTH_CONNECT
 *   (Android 12+) must be granted by the app UI first; a script thread
 *   has no Activity to show the dialog, so a missing grant fails readably
 *   with HID_BLE_PERMISSION_DENIED instead of crashing.
 * - Forcing bonding. If the peer requires encryption, Android shows the
 *   system pairing dialog during connect; pairing with a real box/host
 *   is a with-the-user-present verification step.
 * - Phone-as-BLE-HID-device: see [BleHidTransport] for why the phone is
 *   the GATT client, never the HID peripheral.
 *
 * All blocking waits are bounded by the caller's timeout; every failure
 * is a [HidChannelException] with a stable HID_BLE_* code.
 */
class AndroidBleGattChannelOpener(
    context: Context,
    private val autoReconnect: Boolean = false,
) : BleGattChannelOpener {

    private val appContext: Context = context.applicationContext

    @SuppressLint("MissingPermission") // checked explicitly in checkPermissions()
    override fun open(deviceName: String, timeoutMs: Long): BleGattChannel {
        checkPermissions()
        val manager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: throw HidChannelException(
                "HID_BLE_UNSUPPORTED",
                "本机不支持蓝牙（BluetoothManager 不可用）",
            )
        val adapter = manager.adapter
            ?: throw HidChannelException(
                "HID_BLE_UNSUPPORTED",
                "this device has no Bluetooth adapter",
            )
        if (!adapter.isEnabled) {
            throw HidChannelException(
                "HID_BLE_DISABLED",
                "蓝牙未开启：请打开蓝牙后重试 hidEvent.init({transport:\"ble\"})",
            )
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        val device = findDevice(adapter, deviceName, timeoutMs)
        val remaining = deadline - System.currentTimeMillis()
        if (remaining < 1_000) {
            throw HidChannelException(
                "HID_BLE_TIMEOUT",
                "已找到蓝牙设备 \"$deviceName\"，但 ${timeoutMs}ms 内来不及连接",
            )
        }
        return GattChannel.connect(appContext, device, autoReconnect, remaining)
    }

    private fun checkPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val missing = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            .filter { appContext.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            throw HidChannelException(
                "HID_BLE_PERMISSION_DENIED",
                "缺少蓝牙权限 ${missing.joinToString()}，请先在权限弹窗/应用设置中允许",
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun findDevice(
        adapter: BluetoothAdapter,
        deviceName: String,
        timeoutMs: Long,
    ): BluetoothDevice {
        // A MAC address in deviceName skips the scan entirely (the
        // reliable route once the box/host address is known).
        if (BluetoothAdapter.checkBluetoothAddress(deviceName)) {
            return adapter.getRemoteDevice(deviceName)
        }
        val scanner = adapter.bluetoothLeScanner
            ?: throw HidChannelException(
                "HID_BLE_UNSUPPORTED",
                "蓝牙扫描不可用（蓝牙未开启或本机不支持 BLE）",
            )
        val found = AtomicReference<BluetoothDevice?>(null)
        val latch = CountDownLatch(1)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val advertisedName = result.scanRecord?.deviceName
                val nameMatches = deviceName.isBlank() ||
                    deviceName == BleHidProtocol.DEFAULT_DEVICE_NAME && advertisedName == null ||
                    advertisedName == deviceName
                if (nameMatches && found.compareAndSet(null, result.device)) {
                    latch.countDown()
                }
            }

            override fun onScanFailed(errorCode: Int) {
                latch.countDown()
            }
        }
        val filters = listOf(
            ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(UUID.fromString(BleHidProtocol.SERVICE_UUID)))
                .build(),
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            scanner.startScan(filters, settings, callback)
        } catch (e: SecurityException) {
            throw HidChannelException(
                "HID_BLE_PERMISSION_DENIED",
                "蓝牙扫描被拒绝：${e.message}",
            )
        }
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
        return found.get() ?: throw HidChannelException(
            "HID_BLE_NOT_FOUND",
            "${timeoutMs}ms 内未找到名为 \"$deviceName\" 的 BLE HID 设备：请确认 HID 盒/主控 serve-ble 已启动且蓝牙已开启",
        )
    }

    private class GattChannel private constructor(
        private val gatt: BluetoothGatt,
        private val rx: BluetoothGattCharacteristic,
    ) : BleGattChannel {

        @Volatile override var maxWriteBytes: Int = 20
            private set

        @Volatile private var listener: BleGattChannel.Listener? = null
        private val closed = AtomicBoolean(false)
        private val writeLatch = AtomicReference<CountDownLatch?>(null)
        @Volatile private var writeStatus: Int = BluetoothGatt.GATT_SUCCESS

        override fun setListener(listener: BleGattChannel.Listener?) {
            this.listener = listener
        }

        @SuppressLint("MissingPermission")
        override fun write(packet: ByteArray): Boolean {
            if (closed.get()) return false
            val withResponse =
                rx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
            val latch = CountDownLatch(1)
            writeLatch.set(latch)
            val started = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val type = if (withResponse) {
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    } else {
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    }
                    gatt.writeCharacteristic(rx, packet, type) == BluetoothGatt.GATT_SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    rx.value = packet
                    rx.writeType = if (withResponse) {
                        BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    } else {
                        BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    }
                    @Suppress("DEPRECATION")
                    gatt.writeCharacteristic(rx)
                }
            } catch (e: SecurityException) {
                false
            }
            if (!started) {
                writeLatch.compareAndSet(latch, null)
                return false
            }
            if (!withResponse) return true // stack queues it; no callback
            // Serialize GATT writes: Android allows one outstanding
            // operation, and chunk order is the NDJSON byte order.
            val answered = latch.await(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            return answered && writeStatus == BluetoothGatt.GATT_SUCCESS
        }

        @SuppressLint("MissingPermission")
        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }

        private fun onWriteComplete(status: Int) {
            writeStatus = status
            writeLatch.getAndSet(null)?.countDown()
        }

        private fun onNotifyPacket(packet: ByteArray) {
            listener?.onNotify(packet)
        }

        private fun onLinkLost(reason: String) {
            if (closed.get()) return
            listener?.onDisconnected(reason)
        }

        companion object {
            private const val WRITE_TIMEOUT_MS = 5_000L
            private val CCCD_UUID: UUID =
                UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

            @SuppressLint("MissingPermission")
            fun connect(
                context: Context,
                device: BluetoothDevice,
                autoReconnect: Boolean,
                timeoutMs: Long,
            ): BleGattChannel {
                val ready = CountDownLatch(1)
                val failure = AtomicReference<HidChannelException?>(null)
                val channelRef = AtomicReference<GattChannel?>(null)

                fun fail(code: String, message: String) {
                    failure.compareAndSet(null, HidChannelException(code, message))
                    ready.countDown()
                }

                val callback = object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(
                        gatt: BluetoothGatt,
                        status: Int,
                        newState: Int,
                    ) {
                        when {
                            newState == BluetoothProfile.STATE_CONNECTED -> {
                                // Best effort: larger MTU = fewer packets.
                                // Commands still work at the 20-byte floor
                                // if the peer refuses.
                                runCatching { gatt.requestMtu(247) }
                                if (!gatt.discoverServices()) {
                                    fail(
                                        "HID_BLE_CONNECT_FAILED",
                                        "蓝牙 GATT 服务发现无法启动",
                                    )
                                }
                            }
                            newState == BluetoothProfile.STATE_DISCONNECTED -> {
                                val channel = channelRef.get()
                                if (channel == null) {
                                    fail(
                                        if (status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION) {
                                            "HID_BLE_PAIRING_REQUIRED"
                                        } else {
                                            "HID_BLE_CONNECT_FAILED"
                                        },
                                        "蓝牙连接失败（状态=$status）；如需配对请先在系统蓝牙设置中配对 HID 设备",
                                    )
                                } else {
                                    channel.onLinkLost("蓝牙连接中断（状态=$status）")
                                }
                            }
                        }
                    }

                    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                        if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) {
                            channelRef.get()?.maxWriteBytes = mtu - 3
                        }
                    }

                    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            fail(
                                "HID_BLE_CONNECT_FAILED",
                                "蓝牙 GATT 服务发现失败（状态=$status）",
                            )
                            return
                        }
                        val service = gatt.getService(
                            UUID.fromString(BleHidProtocol.SERVICE_UUID),
                        )
                        val rx = service?.getCharacteristic(
                            UUID.fromString(BleHidProtocol.RX_UUID),
                        )
                        val tx = service?.getCharacteristic(
                            UUID.fromString(BleHidProtocol.TX_UUID),
                        )
                        if (service == null || rx == null || tx == null) {
                            fail(
                                "HID_BLE_SERVICE_NOT_FOUND",
                                "对端未提供 HID 蓝牙服务（${BleHidProtocol.SERVICE_UUID}）",
                            )
                            return
                        }
                        val channel = GattChannel(gatt, rx)
                        channelRef.set(channel)
                        if (!gatt.setCharacteristicNotification(tx, true)) {
                            fail(
                                "HID_BLE_CONNECT_FAILED",
                                "无法开启蓝牙 TX 通知",
                            )
                            return
                        }
                        val cccd = tx.getDescriptor(CCCD_UUID)
                        if (cccd == null) {
                            // Some firmwares notify without a CCCD; hello
                            // ACK is the real proof, so proceed.
                            ready.countDown()
                            return
                        }
                        val started = try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                gatt.writeDescriptor(
                                    cccd,
                                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE,
                                ) == BluetoothGatt.GATT_SUCCESS
                            } else {
                                @Suppress("DEPRECATION")
                                cccd.value =
                                    BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                @Suppress("DEPRECATION")
                                gatt.writeDescriptor(cccd)
                            }
                        } catch (e: SecurityException) {
                            false
                        }
                        if (!started) {
                            fail(
                                "HID_BLE_CONNECT_FAILED",
                                "无法写入蓝牙 TX 通知描述符",
                            )
                        }
                    }

                    override fun onDescriptorWrite(
                        gatt: BluetoothGatt,
                        descriptor: BluetoothGattDescriptor,
                        status: Int,
                    ) {
                        if (descriptor.uuid == CCCD_UUID) {
                            if (status == BluetoothGatt.GATT_SUCCESS) {
                                ready.countDown()
                            } else {
                                fail(
                                    "HID_BLE_CONNECT_FAILED",
                                    "蓝牙 TX 通知描述符写入失败（状态=$status）",
                                )
                            }
                        }
                    }

                    override fun onCharacteristicWrite(
                        gatt: BluetoothGatt,
                        characteristic: BluetoothGattCharacteristic,
                        status: Int,
                    ) {
                        channelRef.get()?.onWriteComplete(status)
                    }

                    // Android 13+ delivers the value directly.
                    override fun onCharacteristicChanged(
                        gatt: BluetoothGatt,
                        characteristic: BluetoothGattCharacteristic,
                        value: ByteArray,
                    ) {
                        channelRef.get()?.onNotifyPacket(value.copyOf())
                    }

                    @Deprecated("pre-Android 13 callback")
                    override fun onCharacteristicChanged(
                        gatt: BluetoothGatt,
                        characteristic: BluetoothGattCharacteristic,
                    ) {
                        @Suppress("DEPRECATION")
                        val value = characteristic.value ?: return
                        channelRef.get()?.onNotifyPacket(value.copyOf())
                    }
                }

                val gatt = try {
                    device.connectGatt(
                        context,
                        autoReconnect,
                        callback,
                        BluetoothDevice.TRANSPORT_LE,
                    )
                } catch (e: SecurityException) {
                    throw HidChannelException(
                        "HID_BLE_PERMISSION_DENIED",
                        "BLE connect denied: ${e.message}",
                    )
                } ?: throw HidChannelException(
                    "HID_BLE_CONNECT_FAILED",
                    "connectGatt returned null for \"${device.address}\"",
                )
                val answered = ready.await(timeoutMs, TimeUnit.MILLISECONDS)
                val error = failure.get()
                val channel = channelRef.get()
                if (!answered || error != null || channel == null) {
                    runCatching { gatt.disconnect() }
                    runCatching { gatt.close() }
                    throw error ?: HidChannelException(
                        "HID_BLE_TIMEOUT",
                        "BLE connect/service discovery did not finish " +
                            "within ${timeoutMs}ms",
                    )
                }
                return channel
            }
        }
    }
}
