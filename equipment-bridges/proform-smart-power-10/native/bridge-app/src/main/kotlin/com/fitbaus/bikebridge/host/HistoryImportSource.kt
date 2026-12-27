// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.content.Context
import java.io.File

internal data class HistoryImportSource(val archive: File, val expectedSha: String) {
    companion object {
        fun locate(context: Context): HistoryImportSource {
            val folder = context.getExternalFilesDir(null)
                ?: throw HistoryFormatException("Import folder unavailable")
            val archive = File(folder, "fitbaus-history.zip")
            val checksum = File(folder, "fitbaus-history.sha256")
            historyRequire(archive.isFile && checksum.isFile,
                "Copy fitbaus-history.zip and fitbaus-history.sha256 into the app's external files folder first.")
            historyRequire(checksum.length() in 64L..128L, "Invalid checksum file")
            val bytes = ByteArray(129)
            val count = checksum.inputStream().use { input ->
                var size = 0
                while (size < bytes.size) {
                    val n = input.read(bytes, size, bytes.size - size)
                    if (n < 0) break
                    size += n
                }
                size
            }
            historyRequire(count in 64..128, "Invalid checksum file")
            val digest = String(bytes, 0, count, Charsets.US_ASCII).trim()
            historyRequire(digest.matches(Regex("[0-9a-f]{64}")), "Checksum file must contain only the lowercase SHA-256")
            return HistoryImportSource(archive, digest)
        }
    }

    fun privateCopy(directory: File): File {
        historyRequire(archive.isFile && archive.length() in 1..HistoryBundleReader.MAX_ARCHIVE,
            "Invalid import archive size")
        val target = File.createTempFile("history-import-", ".zip", directory)
        try {
            archive.inputStream().buffered().use { input ->
                target.outputStream().buffered().use { output ->
                    val buffer = ByteArray(32768)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        historyRequire(total <= HistoryBundleReader.MAX_ARCHIVE, "Archive size limit exceeded")
                        output.write(buffer, 0, count)
                    }
                }
            }
            historyRequire(HistoryBundleReader.archiveSha(target) == expectedSha, "Archive SHA-256 mismatch")
            return target
        } catch (error: Exception) {
            target.delete()
            throw error
        }
    }
}

internal data class HistoryImportStatus(
    val running: Boolean = false,
    val processed: Long = 0,
    val total: Long = 0,
    val message: String = "",
    val succeeded: Boolean = false,
)
