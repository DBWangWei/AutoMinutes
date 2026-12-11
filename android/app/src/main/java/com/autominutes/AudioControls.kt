package com.autominutes

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable fun AudioControls(entry: Entry,audio: AudioPlayer,tasks: UiTasks,compact: Boolean=false) {
    var state by remember(entry.id) { mutableStateOf(PlaybackState()) }
    var seek by remember(entry.id) { mutableStateOf<Float?>(null) }
    LaunchedEffect(entry.id) { while(true) { state=audio.snapshot();delay(200) } }
    val duration=state.durationMs.takeIf { it>0 } ?: entry.durationMs
    if(compact) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(enabled=!entry.localAudioRemoved&&!state.preparing,onClick={tasks.run {
                when {state.playing->audio.pause();state.durationMs>0&&state.positionMs<state.durationMs->audio.resume();else->audio.play(entry)}
            }}) {Text(if(state.playing)"暂停" else "播放")}
            Slider(modifier=Modifier.weight(1f),value=seek ?: state.positionMs.toFloat().coerceIn(0f,duration.toFloat().coerceAtLeast(1f)),
                onValueChange={seek=it},valueRange=0f..duration.toFloat().coerceAtLeast(1f),enabled=!entry.localAudioRemoved,
                onValueChangeFinished={val position=seek?.toLong();seek=null;if(position!=null)tasks.run{audio.play(entry,position)}})
            Text(formatTime(duration),style=MaterialTheme.typography.labelMedium)
        }
        return
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Slider(value=seek ?: state.positionMs.toFloat().coerceIn(0f,duration.toFloat().coerceAtLeast(1f)),
            onValueChange={seek=it},valueRange=0f..duration.toFloat().coerceAtLeast(1f),enabled=!entry.localAudioRemoved,
            onValueChangeFinished={ val position=seek?.toLong();seek=null;if(position!=null) tasks.run { audio.play(entry,position) } })
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(formatTime(seek?.toLong() ?: state.positionMs),style=MaterialTheme.typography.labelMedium)
            Text(formatTime(duration),style=MaterialTheme.typography.labelMedium)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(enabled=!entry.localAudioRemoved && !state.preparing,onClick={tasks.run {
                when {state.playing->audio.pause();state.durationMs>0 && state.positionMs<state.durationMs->audio.resume();else->audio.play(entry)}
            }}) {Text(if(state.preparing) "准备播放…" else if(state.playing) "暂停" else "播放")}
            OutlinedButton(onClick={audio.stop()}) {Text("停止")}
        }
    }
}
