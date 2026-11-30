package com.autominutes

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

fun importAudio(context: Context,repo: Repository,uri: Uri): String {
    val resolver=context.contentResolver
    var name="导入的录音"
    resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { if(it.moveToFirst()) name=it.getString(0) ?: name }
    val extension=name.substringAfterLast('.',"").lowercase()
    require(extension in setOf("m4a","mp4","mp3","wav","ogg","flac","aac","webm")) { "支持 M4A、MP3、WAV、OGG、FLAC、AAC 和 WebM 音频。" }
    val entry=Entry(title=name.substringBeforeLast('.').take(300),status="local_only")
    val file=File(repo.directory(entry.id),"part-0.$extension")
    try {
        resolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { output ->
                val buffer=ByteArray(65536);var total=0L
                while(true) {
                    val n=input.read(buffer);if(n<0) break
                    total+=n;require(total<=64L*1024*1024) { "单个导入文件最大 64 MB。" }
                    output.write(buffer,0,n)
                }
                output.fd.sync()
            }
        } ?: error("无法打开所选文件。")
        val duration=RecordingService.playableDuration(file)
        require(duration in 1..7203000) { "无法读取音频，或时长超过 2 小时。" }
        repo.put(entry.copy(durationMs=duration,parts=listOf(AudioPart(0,file.name,file.length(),Repository.hash(file)))))
        return entry.id
    } catch(e: Exception) {repo.directory(entry.id).deleteRecursively();throw e}
}
