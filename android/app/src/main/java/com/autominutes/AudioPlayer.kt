package com.autominutes

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class AudioPlayer(private val context: Context) {
    private var player: MediaPlayer?=null
    private var generation=0
    var onError: (String) -> Unit = {}
    suspend fun play(entry: Entry,fromMs: Long=0) {
        stop()
        val token=generation
        val repo=Repository.get(context)
        val joined=File(repo.directory(entry.id),"download.m4a")
        val files=if(joined.exists()) listOf(joined) else entry.parts.map { repo.file(entry,it) }.filter { it.exists() }
        check(files.isNotEmpty()) { "Retrieve the audio from the Mac to play it." }
        val durations=withContext(Dispatchers.IO) { files.map { RecordingService.playableDuration(it) } }
        if(generation!=token) return
        var remaining=fromMs.coerceAtLeast(0);var index=0
        while(index<durations.lastIndex && remaining>=durations[index]) { remaining-=durations[index];index++ }
        fun startPart(i: Int,offset: Long) {
            if(generation!=token || i>=files.size) return
            player=MediaPlayer().apply {
                setDataSource(files[i].absolutePath)
                setOnPreparedListener { seekTo(offset.toInt());start() }
                setOnCompletionListener { release();player=null;startPart(i+1,0) }
                setOnErrorListener { _,_,_ -> onError("Could not play this audio segment.");stop();true }
                prepareAsync()
            }
        }
        startPart(index,remaining)
    }
    fun stop() { generation++;runCatching { player?.release() };player=null }
}
