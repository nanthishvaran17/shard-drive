package com.drivepool.app.domain.hash

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

object ChecksumUtil {
    fun sha256Hex(file: File): String = sha256Hex(file, 0L, file.length())

    fun sha256Hex(file: File, offset: Long, length: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            var remaining = length
            while (remaining > 0L) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val read = raf.read(buffer, 0, toRead)
                if (read <= 0) break
                digest.update(buffer, 0, read)
                remaining -= read
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
