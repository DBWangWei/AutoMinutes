package com.autominutes

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class PlaybackState(val positionMs: Long=0,val durationMs: Long=0,val playing: Boolean=false,val preparing: Boolean=false)

class AudioPlayer(private val context: Context) {
    private var player: MediaPlayer?=null
    private var generation=0
    private var offsetMs=0L
    private var totalMs=0L
    private var prepared=false
    private var ended=false
    var onError: (String) -> Unit = {}
    fun snapshot(): PlaybackState = PlaybackState(
        if(ended) totalMs else offsetMs+if(prepared) runCatching { player?.currentPosition?.toLong() ?: 0 }.getOrDefault(0) else 0,
        totalMs,prepared && runCatching { player?.isPlaying==true }.getOrDefault(false),player!=null && !prepared)
    fun pause() { if(prepared) player?.pause() }
    fun resume() { if(prepared) player?.start() }
    suspend fun play(entry: Entry,fromMs: Long=0) {
        stop()
        val token=generation
        val repo=Repository.get(context)
        val joined=File(repo.directory(entry.id),"download.m4a")
        val files=if(joined.exists()) listOf(joined) else entry.parts.map { repo.file(entry,it) }
        check(files.isNotEmpty() && files.all { it.isFile }) { "本地音频不完整，无法播放。" }
        val durations=withContext(Dispatchers.IO) { files.map { RecordingService.playableDuration(it) } }
        check(durations.all { it>0 }) { "音频无法解码。" }
        if(generation!=token) return
        totalMs=durations.sum()
        var remaining=fromMs.coerceIn(0,(totalMs-1).coerceAtLeast(0));var index=0
        while(index<durations.lastIndex && remaining>=durations[index]) { remaining-=durations[index];index++ }
        fun startPart(i: Int,offset: Long) {
            if(generation!=token) return
            if(i>=files.size) { ended=true;prepared=false;player=null;return }
            offsetMs=durations.take(i).sum();prepared=false
            player=MediaPlayer().apply {
                setDataSource(files[i].absolutePath)
                setOnPreparedListener { if(generation==token) { prepared=true;seekTo(offset.toInt());start() } }
                setOnCompletionListener { release();player=null;prepared=false;startPart(i+1,0) }
                setOnErrorListener { _,_,_ -> onError("无法播放这段音频。");stop();true }
                prepareAsync()
            }
        }
        startPart(index,remaining)
    }
    fun stop() { generation++;runCatching { player?.release() };player=null;prepared=false;offsetMs=0;totalMs=0;ended=false }
}
