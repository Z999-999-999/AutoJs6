package com.yuyan.imemodule.utils

import java.io.File
import java.util.zip.ZipInputStream

/**
 * @return top-level files in zip file
 */
fun ZipInputStream.extract(destDir: File): List<File> {
    var entry = nextEntry
    val canonicalDest = destDir.canonicalPath
    while (entry != null) {
        if (!entry.isDirectory) {
            val file = File(destDir, entry.name)
            if (!file.canonicalPath.startsWith(canonicalDest)) throw SecurityException()
            file.parentFile?.mkdirs()
            copyTo(file.outputStream())
        } else {
            val dir = File(destDir, entry.name)
            if (!dir.canonicalPath.startsWith(canonicalDest)) throw SecurityException()
            dir.mkdirs()
        }
        entry = nextEntry
    }
    return destDir.listFiles()?.toList() ?: emptyList()
}
