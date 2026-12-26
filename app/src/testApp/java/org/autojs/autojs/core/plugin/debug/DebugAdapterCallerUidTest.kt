package org.autojs.autojs.core.plugin.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * Who may call the host broker when the drawer switch opens the listener: the built-in debugger runs in the host's own
 * UID and must open without the external plugin package installed; an external same-signer plugin keeps its package UID.
 * zh-CN: 抽屉开关打开监听时谁可以调用宿主 broker: 内置调试器运行在宿主自身 UID 下, 必须在未安装外置插件包时也能打开;
 * 外置同签名插件保持其包 UID.
 */
class DebugAdapterCallerUidTest {

    @Test
    fun builtInDebuggerUsesTheHostUidWithoutLookingUpThePluginPackage() {
        val uid = DebugAdapterSessionController.resolveCallerUid(
            usesBuiltIn = true,
            hostUid = 10123,
            pluginUid = { fail("the external plugin package must not be looked up for the built-in debugger"); -1 },
        )
        assertEquals(10123, uid)
    }

    @Test
    fun externalPluginKeepsItsPackageUid() {
        val uid = DebugAdapterSessionController.resolveCallerUid(
            usesBuiltIn = false,
            hostUid = 10123,
            pluginUid = { 10456 },
        )
        assertEquals(10456, uid)
    }
}
