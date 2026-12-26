package org.autojs.feature.cloud

import android.app.Activity
import android.content.Context
import java.lang.reflect.Proxy

/**
 * Manual screen-capture pre-authorization for cloud packaged apps.
 *
 * Holds a lease on the process-wide shared screen capture session
 * (app module ScreenCaptureSessions, reached by reflection because
 * feature modules cannot depend on the app module), so a dispatched
 * JS task calling requestScreenCapture() joins the already-consented
 * session instead of popping the MediaProjection dialog mid-task.
 * The lease is kept until the session stops or the process dies.
 */
object ScreenCapturePreauth {

    @Volatile
    private var lease: Any? = null

    @Volatile
    private var requesting = false

    fun isGranted(): Boolean {
        val current = lease
        if (current != null && runCatching {
                current.javaClass.getMethod("isValid").invoke(current) as Boolean
            }.getOrDefault(false)
        ) return true
        // A consented session held by the process keep-alive lease
        // (any earlier script/pre-auth in this process) also counts:
        // later capture scripts join it without a dialog.
        return runCatching {
            Class.forName(
                "org.autojs.autojs.core.image.capture.ScreenCaptureSessions",
            ).getMethod("hasKeepAlive").invoke(null) as Boolean
        }.getOrDefault(false)
    }

    fun statusText(): String = when {
        isGranted() -> "已授权"
        requesting -> "申请中"
        else -> "未授权（连接设置 → 权限里可手动申请）"
    }

    fun request(activity: Activity, done: (granted: Boolean, error: String?) -> Unit) {
        if (isGranted()) {
            done(true, null)
            return
        }
        if (requesting) return
        requesting = true
        runCatching {
            val sessions = Class.forName(
                "org.autojs.autojs.core.image.capture.ScreenCaptureSessions",
            )
            val spec = sessions.getMethod(
                "spec",
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
            // Portrait (1 = Configuration.ORIENTATION_PORTRAIT), not auto (0): dispatched scripts conventionally call
            // requestScreenCapture(false), which maps to an explicit portrait
            // request, and an explicit orientation cannot join an auto session
            // (ScreenCaptureCompatibility), so an auto pre-auth lease would
            // still pop the consent dialog mid-task.
            ).invoke(null, 1, -1, -1, false)
            val callbackClass = Class.forName(
                "org.autojs.autojs.core.image.capture.ScreenCaptureLeaseTable\$Callback",
            )
            val callback = Proxy.newProxyInstance(
                callbackClass.classLoader, arrayOf(callbackClass),
            ) { _, method, args ->
                when (method.name) {
                    "onGranted" -> {
                        lease = args?.firstOrNull()
                        requesting = false
                        done(isGranted(), null)
                    }
                    "onDenied" -> {
                        requesting = false
                        done(false, null)
                    }
                    "onFailed" -> {
                        requesting = false
                        done(false, (args?.firstOrNull() as? Throwable)?.message)
                    }
                    "onSessionStopped" -> {
                        lease = null
                    }
                }
                null
            }
            sessions.getMethod(
                "acquire",
                spec.javaClass, String::class.java, Context::class.java,
                callbackClass, String::class.java,
            ).invoke(null, spec, "cloud-manual", activity, callback, "云控手动截图授权")
        }.onFailure {
            requesting = false
            done(false, it.cause?.message ?: it.message)
        }
    }
}
