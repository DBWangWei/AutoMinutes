package com.autominutes

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.Locale

private val audioExtensions = setOf("m4a", "mp4", "mp3", "wav", "ogg", "flac", "aac", "webm", "3gp", "amr", "mka", "m4b")
private val extensionAliases = mapOf("wave" to "wav", "oga" to "ogg", "opus" to "ogg", "3gpp" to "3gp", "3g2" to "3gp", "awb" to "amr")
private val mimeExtensions = mapOf(
    "audio/mp4" to "m4a", "audio/m4a" to "m4a", "audio/x-m4a" to "m4a",
    "audio/mpeg" to "mp3", "audio/mp3" to "mp3", "audio/wav" to "wav",
    "audio/x-wav" to "wav", "audio/ogg" to "ogg", "application/ogg" to "ogg",
    "audio/flac" to "flac", "audio/x-flac" to "flac", "audio/aac" to "aac",
    "audio/webm" to "webm", "audio/3gpp" to "3gp", "audio/3gpp2" to "3gp",
    "audio/amr" to "amr", "audio/amr-wb" to "amr", "audio/x-matroska" to "mka",
    "audio/x-m4b" to "m4b"
)

internal fun audioExtension(name: String, mime: String?, header: ByteArray): String? {
    val suffix = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val known = (extensionAliases[suffix] ?: suffix).takeIf { it in audioExtensions }
    fun matches(offset: Int, text: String) =
        header.size >= offset + text.length && text.indices.all { header[offset + it].toInt() == text[it].code }

    return when {
        matches(4, "ftyp") -> when {
            matches(8, "3g") -> "3gp"
            known in setOf("mp4", "3gp", "m4b") -> known
            else -> "m4a"
        }
        matches(0, "#!AMR") -> "amr"
        matches(0, "RIFF") && matches(8, "WAVE") -> "wav"
        matches(0, "OggS") -> "ogg"
        matches(0, "fLaC") -> "flac"
        matches(0, "ID3") && known == null -> mimeExtensions[mime] ?: "mp3"
        else -> known ?: mimeExtensions[mime?.lowercase(Locale.ROOT)]
    }
}

/** Returns the positive length of a readable audio track, or null. */
internal fun readAudioDuration(file: File): Long? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        val tracks = (0 until extractor.trackCount).map(extractor::getTrackFormat)
        val audio = tracks.filter { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        if (audio.isEmpty()) return null
        return RecordingService.playableDuration(file).takeIf { it > 0 } ?: audio.mapNotNull {
            if (it.containsKey(MediaFormat.KEY_DURATION)) it.getLong(MediaFormat.KEY_DURATION) / 1000 else null
        }.maxOrNull()?.takeIf { it > 0 }
    } catch (_: IOException) {
        return null
    } catch (_: RuntimeException) {
        return null
    } finally {
        extractor.release()
    }
}

fun importAudio(context: Context, repo: Repository, uri: Uri): String {
    val resolver = context.contentResolver
    val name = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "导入的录音"
    val mime = runCatching { resolver.getType(uri) }.getOrNull()
    val entry = Entry(title = name.substringBeforeLast('.').ifBlank { "导入的录音" }.take(300), status = "local_only")
    val directory = repo.directory(entry.id)
    val pending = File(directory, "import.partial")
    try {
        val source = try {
            resolver.openInputStream(uri)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } ?: error("无法打开文件。若文件在云端，请先下载到手机再试。")
        val extension = source.buffered().use { input ->
            input.mark(16)
            val header = ByteArray(16)
            var size = 0
            while (size < header.size) {
                val count = input.read(header, size, header.size - size)
                if (count <= 0) break
                size += count
            }
            input.reset()
            val detected = audioExtension(name, mime, header.copyOf(size))
                ?: error("请选择 M4A、MP3、WAV、OGG、FLAC、AAC、3GP、AMR、MKA、M4B 或 WebM 音频文件。")
            pending.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= 64L * 1024 * 1024) { "文件超过 64 MB，请分成几段后再导入。" }
                    output.write(buffer, 0, n)
                }
                output.fd.sync()
            }
            detected
        }
        val file = File(directory, "part-0.$extension")
        check(pending.renameTo(file)) { "无法保存到手机，请检查存储空间。" }
        val duration = readAudioDuration(file)
            ?: error("无法读取音轨。请选择其他音频，或导出为 M4A 或 MP3 后重试。")
        require(duration <= 7_203_000) { "音频超过 2 小时，请分成几段后再导入。" }
        repo.put(entry.copy(durationMs = duration,
            parts = listOf(AudioPart(0, file.name, file.length(), Repository.hash(file)))))
        return entry.id
    } catch (e: Exception) {
        directory.deleteRecursively()
        throw e
    }
}
