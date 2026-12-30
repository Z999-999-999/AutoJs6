package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.ThreeProbeDebuggerContract
import java.security.MessageDigest

/**
 * Admits only the installed AutoJs6 host to `openServer` and to the session Binder (roadmap T24): the calling UID must
 * be the host package's UID, the host must be at least the build that ships the contract, and both APKs must carry the
 * same signer set. The manifest permission `org.autojs.permission.PLUGIN` keeps strangers from binding at all; this
 * check is the second line for a caller that obtained the permission anyway.
 * zh-CN: 只允许已安装的 AutoJs6 宿主调用 `openServer` 与会话 Binder (路线图 T24): 调用方 UID 必须是宿主包的 UID, 宿主版本不低于带契约的
 * 构建, 两个 APK 的签名者集合相同. Manifest 权限 `org.autojs.permission.PLUGIN` 让陌生应用根本无法绑定; 对设法取得该权限的调用方,
 * 这里是第二道检查.
 */
internal class HostCallerVerifier(context: Context) {

    private val packageManager = context.applicationContext.packageManager

    private val pluginPackageName = context.applicationContext.packageName

    /**
     * The calling UID once it passed every check.
     * zh-CN: 通过全部检查后的调用方 UID.
     */
    fun enforceHost(): Int = Binder.getCallingUid().also(::enforceHostUid)

    fun enforceSessionOwner(expectedUid: Int) {
        val callingUid = Binder.getCallingUid()
        if (callingUid != expectedUid) throw SecurityException("The debug adapter session belongs to another caller")
        enforceHostUid(callingUid)
    }

    private fun enforceHostUid(callingUid: Int) {
        val hostPackage = ThreeProbeDebuggerContract.HOST_PACKAGE_NAME
        val installedUid = try {
            packageManager.getApplicationInfo(hostPackage, 0).uid
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        val packagesForUid = packageManager.getPackagesForUid(callingUid)?.toSet().orEmpty()
        val pluginSigners = signerDigests(pluginPackageName)
        val hostSigners = signerDigests(hostPackage)
        val hostVersionCode = installedVersionCode(hostPackage)
        if (
            installedUid == null ||
            callingUid != installedUid ||
            hostPackage !in packagesForUid ||
            hostVersionCode == null ||
            hostVersionCode < ThreeProbeDebuggerContract.REQUIRED_HOST_VERSION ||
            pluginSigners.isEmpty() ||
            pluginSigners != hostSigners
        ) {
            throw SecurityException("Caller is not the installed same-signer AutoJs6 host")
        }
    }

    private fun installedVersionCode(packageName: String): Long? = try {
        val packageInfo = packageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun signerDigests(packageName: String): Set<String> {
        val packageInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                packageInfo(packageName, PackageManager.GET_SIGNATURES)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            return emptySet()
        }
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.signingInfo?.apkContentsSigners.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            packageInfo.signatures.orEmpty()
        }
        return signers.mapTo(linkedSetOf()) { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
        }
    }

    private fun packageInfo(packageName: String, flags: Int): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, flags)
        }

}
