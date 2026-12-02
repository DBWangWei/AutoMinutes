package com.autominutes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable fun CaptureTranscriptDialog(target:Pairing,id:String,tasks:UiTasks,title:String="音频详情",local:Entry?=null,onDismiss:()->Unit) {
    val context=LocalContext.current
    val audio=remember(id){AudioPlayer(context).also {it.onError=tasks::message}}
    DisposableEffect(id){onDispose {audio.stop()}}
    var result by remember(id){mutableStateOf<JSONObject?>(null)}
    var error by remember(id){mutableStateOf<String?>(null)}
    var refresh by remember(id){mutableIntStateOf(0)}
    val path="/v1/spaces/captures/$id/transcript"
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val listState=rememberLazyListState()
    var updated by remember(id){mutableStateOf(false)}
    LaunchedEffect(id,refresh,lifecycle){
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            while(true){
                try{
                    val previous=result
                    val suffix=if(previous?.optString("status")=="ready"&&previous.has("updatedAt")) "?since=${previous.getDouble("updatedAt")}" else ""
                    val value=withContext(Dispatchers.IO){Api(target).request("GET",path+suffix)}
                    if(!value.optBoolean("unchanged")){
                        updated=previous?.optString("status")=="ready" && previous.optDouble("updatedAt")!=value.optDouble("updatedAt")
                        result=value
                    }
                    error=null
                }catch(e:Exception){
                    if(e is kotlinx.coroutines.CancellationException)throw e
                    val denied=e is ApiException&&e.code in setOf(401,403,404,410)
                    error=if(denied)"此上传已撤回或无权访问。" else "暂时无法连接服务器，当前文字可能不是最新。"
                    if(denied){result=null;break}
                }
                delay(if(result?.optString("status") in setOf("ready","failed"))30000L else 5000L)
            }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val dialogView = androidx.compose.ui.platform.LocalView.current
        SideEffect {
            val window = (dialogView.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
            if (window != null) {
                window.setDimAmount(0f)
                androidx.core.view.WindowCompat.getInsetsController(window, dialogView).apply {
                    isAppearanceLightStatusBars = true
                    isAppearanceLightNavigationBars = true
                }
            }
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                DetailBar(target.groupTitle(), onBack = onDismiss) {
                    TextButton(onClick = { refresh++ }) { Text("刷新", style = MaterialTheme.typography.bodyLarge) }
                }
                val status = result?.optString("status")
                val segments = result?.optJSONArray("segments")?.objects().orEmpty()
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(
                            start = AppLayout.pageInset, end = AppLayout.pageInset, top = 12.dp, bottom = 24.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        item { Text(title, style = MaterialTheme.typography.headlineSmall.copy(
                            lineBreak = androidx.compose.ui.text.style.LineBreak.Heading
                        )) }
                        item {
                            if (local != null && !local.localAudioRemoved) AudioControls(local, audio, tasks)
                            else Text("本机没有此音频。", style = MaterialTheme.typography.bodyMedium)
                        }
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                HorizontalDivider()
                                Text("文字稿", style = MaterialTheme.typography.titleLarge)
                                if (updated) Text("文字稿已更新", color = MaterialTheme.colorScheme.primary)
                                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            }
                        }
                        if (status == "ready") {
                            result?.stringOrNull("speakerError")?.takeIf(String::isNotBlank)?.let { message ->
                                item { Text(message) }
                            }
                            if (segments.isEmpty()) item { Text("未识别到可转写的语音。") }
                            items(segments) { segment ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    val time = formatTime((segment.optDouble("start") * 1000).toLong())
                                    val speaker = segment.stringOrNull("speaker") ?: "未区分说话人"
                                    Text("$time · $speaker", style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary)
                                    Text(segment.optString("text").trim())
                                }
                            }
                        } else if (result != null || error == null) {
                            item {
                                Text(when (status) {
                                    "queued" -> "等待转写"
                                    "running" -> "正在转写和区分说话人…"
                                    "awaiting_upload" -> "上传完成后自动转写"
                                    "failed" -> "转写失败，原始音频已保留。"
                                    else -> "正在获取转写…"
                                })
                                if (status == "failed") TextButton(onClick = {
                                    tasks.run {
                                        withContext(Dispatchers.IO) { Api(target).request("POST", "$path/retry", JSONObject()) }
                                        result = null
                                        refresh++
                                    }
                                }) { Text("重试转写") }
                            }
                        }
                    }
                }
            }
        }
    }
}
