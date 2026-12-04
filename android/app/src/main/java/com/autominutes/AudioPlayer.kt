package com.autominutes

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class PlaybackState(val positionMs: Long=0,val durationMs: Long=0,val playing: Boolean=false,val preparing: Boolean=false)

/** One playback pipeline for the recording; upcoming parts are buffered before transition. */
class AudioPlayer(private val context: Context) {
    private var player: ExoPlayer?=null
    private var generation=0
    private var durations=emptyList<Long>()
    private var totalMs=0L
    private var preparing=false
    private var sourceKey: String?=null
    var onError: (String) -> Unit = {}

    fun snapshot(): PlaybackState {
        val active=player
        val ended=active?.playbackState==Player.STATE_ENDED
        val position=if(ended) totalMs else durations.take(active?.currentMediaItemIndex?.coerceAtLeast(0) ?: 0).sum()+(active?.currentPosition ?: 0L)
        // Keep Pause available while buffering, so a user can cancel pending playback.
        val playing=active?.playWhenReady==true && !ended
        return PlaybackState(position.coerceIn(0,totalMs),totalMs,playing,
            preparing)
    }
    fun pause() { player?.pause() }
    fun resume() {
        player?.let { if(it.playbackState==Player.STATE_ENDED) it.seekTo(0,0L);it.play() }
    }
    suspend fun play(entry: Entry,fromMs: Long=0) {
        val key=entry.id+":"+entry.parts.joinToString { it.fileName+":"+it.sha256 }
        player?.takeIf { sourceKey==key }?.let { active ->
            val (index,offset)=locate(fromMs)
            active.seekTo(index,offset);active.play();return
        }
        stop()
        val token=generation
        preparing=true
        try {
            val repo=Repository.get(context)
            val joined=File(repo.directory(entry.id),"download.m4a")
            val files=if(joined.exists()) listOf(joined) else entry.parts.map { repo.file(entry,it) }
            val lengths=withContext(Dispatchers.IO) {
                check(files.isNotEmpty() && files.all { it.isFile }) { "本地音频不完整，无法播放。" }
                files.map { RecordingService.playableDuration(it).takeIf { duration -> duration > 0 } ?: readAudioDuration(it) ?: 0L }
            }
            if(generation!=token) return
            check(lengths.all { it>0 }) { "音频无法解码。" }
            durations=lengths;totalMs=lengths.sum()
            val (index,remaining)=locate(fromMs)
            val active=ExoPlayer.Builder(context.applicationContext).build()
            player=active;sourceKey=key
            active.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),true)
            active.setHandleAudioBecomingNoisy(true)
            active.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if(generation!=token || player!==active) return
                    stop();onError("无法播放这段音频，请重试。")
                }
            })
            active.setMediaItems(files.map { MediaItem.fromUri(android.net.Uri.fromFile(it)) },index,remaining)
            active.prepare()
            active.play()
        } catch(e: Exception) {
            if(generation==token) stop()
            throw e
        } finally {
            if(generation==token) preparing=false
        }
    }
    private fun locate(fromMs: Long): Pair<Int,Long> {
        var remaining=fromMs.coerceIn(0,(totalMs-1).coerceAtLeast(0));var index=0
        while(index<durations.lastIndex && remaining>=durations[index]) { remaining-=durations[index];index++ }
        return index to remaining
    }
    fun stop() {
        generation++
        player?.release();player=null;sourceKey=null;durations=emptyList();totalMs=0;preparing=false
    }
}
