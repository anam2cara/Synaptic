package com.synaptic.ai.ui.chat

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.synaptic.ai.AppPreferences
import com.synaptic.ai.llm.LlamaJNI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object ImportModelHelper {

    private const val GGUF_PREFIX_SIZE = 8
    private const val STORAGE_RESERVE_BYTES = 16L * 1024L * 1024L

    suspend fun importModel(context: Context, uri: Uri, fileName: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val appContext = context.applicationContext
                val modelsDir = File(appContext.filesDir, "models")
                if (!modelsDir.exists() && !modelsDir.mkdirs()) {
                    throw IllegalStateException("Gagal membuat direktori model privat.")
                }
                if (!modelsDir.isDirectory || !modelsDir.canWrite()) {
                    throw IllegalStateException("Direktori model aplikasi tidak dapat ditulis.")
                }

                val safeName = fileName
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    .ifBlank { "model.gguf" }

                require(safeName.endsWith(".gguf", ignoreCase = true)) {
                    "File yang dipilih harus berekstensi .gguf."
                }

                val expectedSize = runCatching {
                    appContext.contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.SIZE),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                            cursor.getLong(index).takeIf { it > 0L }
                        } else null
                    }
                }.getOrNull()

                if (expectedSize != null) {
                    val available = StatFs(modelsDir.absolutePath).availableBytes
                    val required = if (expectedSize > Long.MAX_VALUE - STORAGE_RESERVE_BYTES) {
                        Long.MAX_VALUE
                    } else {
                        expectedSize + STORAGE_RESERVE_BYTES
                    }
                    require(available >= required) {
                        "Penyimpanan tidak cukup. File ${expectedSize / 1_048_576} MB, tersedia ${available / 1_048_576} MB."
                    }
                }

                val tempFile = File(modelsDir, ".${safeName}.${System.nanoTime()}.part")
                var validatedHeaderSize = 0
                try {
                    val copiedBytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                        val prefix = ByteArray(GGUF_PREFIX_SIZE)
                        var prefixRead = 0
                        while (prefixRead < prefix.size) {
                            val count = input.read(prefix, prefixRead, prefix.size - prefixRead)
                            if (count < 0) break
                            if (count == 0) continue
                            prefixRead += count
                        }
                        require(prefixRead == GGUF_PREFIX_SIZE) { "Header GGUF terpotong atau file terlalu kecil." }

                        val magicValid = prefix[0] == 0x47.toByte() &&
                            prefix[1] == 0x47.toByte() &&
                            prefix[2] == 0x55.toByte() &&
                            prefix[3] == 0x46.toByte()
                        require(magicValid) { "File bukan GGUF: magic header tidak cocok." }

                        val prefixView = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN)
                        val version = prefixView.getInt(4)
                        require(version in 1..3) { "Versi GGUF tidak didukung: $version" }
                        val headerSize = if (version == 1) 16 else 24
                        val header = ByteArray(headerSize)
                        System.arraycopy(prefix, 0, header, 0, prefix.size)
                        var headerRead = prefix.size
                        while (headerRead < header.size) {
                            val count = input.read(header, headerRead, header.size - headerRead)
                            if (count < 0) break
                            if (count == 0) continue
                            headerRead += count
                        }
                        require(headerRead == headerSize) { "Header GGUF terpotong atau file terlalu kecil." }

                        val headerView = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                        val tensorCount = if (version == 1) {
                            headerView.getInt(8).toLong() and 0xFFFFFFFFL
                        } else {
                            headerView.getLong(8)
                        }
                        val metadataCount = if (version == 1) {
                            headerView.getInt(12).toLong() and 0xFFFFFFFFL
                        } else {
                            headerView.getLong(16)
                        }
                        require(tensorCount in 1..1_000_000L) { "Jumlah tensor GGUF tidak valid: $tensorCount" }
                        require(metadataCount in 1..100_000L) { "Jumlah metadata GGUF tidak valid: $metadataCount" }
                        validatedHeaderSize = headerSize

                        FileOutputStream(tempFile).use { output ->
                            output.write(header)
                            var total = header.size.toLong()
                            val buffer = ByteArray(1024 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count == 0) continue
                                output.write(buffer, 0, count)
                                total += count
                                if (expectedSize != null && total > expectedSize) {
                                    throw IllegalStateException("Sumber mengirim data melebihi ukuran yang dilaporkan.")
                                }
                            }
                            output.flush()
                            output.fd.sync()
                            total
                        }
                    } ?: throw IllegalStateException("Android File Picker tidak dapat membuka file.")

                    require(copiedBytes > validatedHeaderSize.toLong()) { "File model kosong atau tidak lengkap." }
                    require(tempFile.length() == copiedBytes) { "Ukuran file sementara tidak cocok setelah penyalinan." }
                    if (expectedSize != null) {
                        require(copiedBytes == expectedSize) {
                            "Import tidak lengkap: $copiedBytes dari $expectedSize byte."
                        }
                    }

                    // Parse the copied temporary file with the same native GGUF
                    // metadata path used by LlmManager before it becomes visible
                    // in the model list. This is still a streaming metadata read.
                    val nativeMetadata = try {
                        LlamaJNI().getModelMetadata(tempFile.absolutePath)
                    } catch (error: Exception) {
                        throw IllegalArgumentException(
                            "Parser native GGUF gagal membaca metadata: ${error.message}",
                            error
                        )
                    } ?: throw IllegalArgumentException(
                        "GGUF ditolak: header atau metadata native tidak valid."
                    )

                    require(nativeMetadata.totalSize == copiedBytes) {
                        "Ukuran metadata native tidak cocok dengan hasil impor."
                    }
                    require(nativeMetadata.nLayer > 0) {
                        "Metadata GGUF tidak memiliki jumlah layer yang valid."
                    }
                    require(nativeMetadata.nCtxTrain > 0) {
                        "Metadata GGUF tidak memiliki context_length yang valid."
                    }

                    val baseName = safeName.removeSuffixIgnoreCase(".gguf")
                    var finalFile = File(modelsDir, "$baseName.gguf")
                    var index = 1
                    while (finalFile.exists()) {
                        finalFile = File(modelsDir, "${baseName}_$index.gguf")
                        index++
                    }

                    require(tempFile.renameTo(finalFile)) {
                        "Gagal memfinalisasi file ke penyimpanan privat Synaptic."
                    }

                    AppPreferences(appContext).modelPath = finalFile.absolutePath
                    finalFile.absolutePath
                } finally {
                    if (tempFile.exists()) tempFile.delete()
                }
            }
        }

    private fun String.removeSuffixIgnoreCase(suffix: String): String =
        if (endsWith(suffix, ignoreCase = true)) dropLast(suffix.length) else this
}