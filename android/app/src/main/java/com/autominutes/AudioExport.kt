package com.autominutes

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

suspend fun exportOriginalAudio(context: Context,repo: Repository,entry: Entry) {
    val files=withContext(Dispatchers.IO) {
        check(entry.parts.isNotEmpty()) { "没有可导出的音频。" }
        val folder=File(context.cacheDir,"exports/audio-${entry.id}").apply {mkdirs()}
        entry.parts.map { part ->
            val source=repo.file(entry,part)
            check(source.isFile && source.length()==part.sizeBytes && Repository.hash(source)==part.sha256) { "本地音频缺失或已改变。" }
            val destination=File(folder,"${entry.id}-part-${part.index.toString().padStart(4,'0')}.${source.extension}")
            source.copyTo(destination,overwrite=true)
            destination
        }
    }
    val uris=ArrayList<Uri>(files.map { FileProvider.getUriForFile(context,"${context.packageName}.files",it) })
    val intent=Intent(if(uris.size==1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type="audio/*"
        if(uris.size==1) putExtra(Intent.EXTRA_STREAM,uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData=ClipData.newRawUri("原始录音",uris[0]).apply {uris.drop(1).forEach {addItem(ClipData.Item(it))}}
    }
    context.startActivity(Intent.createChooser(intent,"导出原始音频"))
}
