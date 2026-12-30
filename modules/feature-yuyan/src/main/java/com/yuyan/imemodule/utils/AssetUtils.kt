package com.yuyan.imemodule.utils

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import org.tukaani.xz.XZInputStream

object AssetUtils {
    private const val BUFFER_BYTES = 64 * 1024

    /**
     * 递归复制 assets 目录到目标目录。
     * 返回 true 仅当全部文件复制成功且长度与 asset 一致；
     * 单文件先写同目录临时文件再 rename，避免进程被杀/断电时留下截断文件被引擎加载。
     */
    @JvmStatic
    fun copyFileOrDir(context: Context, parent: String, path: String, destParent: String, overwrite: Boolean): Boolean {
        val assetManager = context.assets
        return try {
            val assetPath = File(parent, path).path
            val assets = assetManager.list(assetPath)
            if (assets.isNullOrEmpty()) {
                copyFile(context, parent, path, destParent, overwrite)
            } else {
                val dir = File(destParent, path)
                if (!dir.exists() && !dir.mkdirs()) return false
                var ok = true
                for (asset in assets) {
                    val subPath = File(path, asset).path
                    if (!copyFileOrDir(context, parent, subPath, destParent, overwrite)) ok = false
                }
                ok
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /** asset 的未压缩长度；取不到时返回 -1（不做长度校验）。 */
    @JvmStatic
    fun assetLength(context: Context, assetPath: String): Long = try {
        context.assets.openFd(assetPath).use { it.length }
    } catch (e: Exception) {
        try {
            context.assets.open(assetPath).use { it.available().toLong() }
        } catch (e2: Exception) {
            -1L
        }
    }

    private fun copyFile(context: Context, parentAssetPath: String, filename: String, destParent: String, overwrite: Boolean): Boolean {
        val assetPath = File(parentAssetPath, filename).path
        // 词库大文件以 .xz 打包（构建时压缩）：落盘时解压并去掉 .xz 后缀，
        // 引擎看到的文件与未压缩版完全一致。解压后长度由 RimeDataInstaller
        // 的期望长度表校验，这里不做 asset 长度比对。
        val isXz = filename.endsWith(".xz")
        val destName = if (isXz) filename.removeSuffix(".xz") else filename
        val newFile = File(destParent, destName)
        val expected = if (isXz) -1L else assetLength(context, assetPath)
        if (newFile.exists() && !overwrite) {
            return expected < 0 || newFile.length() == expected
        }
        val parentDir = newFile.parentFile ?: return false
        if (!parentDir.exists() && !parentDir.mkdirs()) return false
        val tmpFile = File(parentDir, newFile.name + ".tmp-copy")
        return try {
            context.assets.open(assetPath).use { rawInput ->
                val input = if (isXz) XZInputStream(rawInput) else rawInput
                FileOutputStream(tmpFile).use { out ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            if (expected >= 0 && tmpFile.length() != expected) {
                tmpFile.delete()
                return false
            }
            if (newFile.exists() && !newFile.delete()) {
                tmpFile.delete()
                return false
            }
            if (!tmpFile.renameTo(newFile)) {
                tmpFile.delete()
                return false
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            tmpFile.delete()
            false
        }
    }
}
