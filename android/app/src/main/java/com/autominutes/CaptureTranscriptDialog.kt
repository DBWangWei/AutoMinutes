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
    Dialog(onDismissRequest=onDismiss,properties=DialogProperties(usePlatformDefaultWidth=false)) {Surface(Modifier.fillMaxSize()){Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){TextButton(onClick=onDismiss){Text("‹ ${target.groupTitle()}")};TextButton(onClick={refresh++}){Text("刷新")}}
        Text(title,style=MaterialTheme.typography.headlineSmall,modifier=Modifier.padding(vertical=20.dp))
        if(local!=null&&!local.localAudioRemoved)AudioControls(local,audio,tasks)
        else Text("本机没有此音频，文字稿可在下方查看。",style=MaterialTheme.typography.bodySmall)
        HorizontalDivider(Modifier.padding(vertical=16.dp))
        Text("文字稿",style=MaterialTheme.typography.titleLarge,modifier=Modifier.padding(bottom=16.dp))
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
            if(updated)Text("文字稿已更新",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            val status=result?.optString("status")
            if(status=="ready"){
                result?.optString("speakerError")?.takeIf{it.isNotBlank()&&it!="null"}?.let{Text(it)}
                val segments=result?.optJSONArray("segments")?.objects().orEmpty()
                if(segments.isEmpty())Text("未识别到可转写的语音。")
                SelectionContainer { LazyColumn(Modifier.fillMaxWidth().weight(1f,false),state=listState,verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    items(segments){segment->Column{
                        Text("${formatTime((segment.optDouble("start")*1000).toLong())} · ${segment.stringOrNull("speaker") ?: "未区分说话人"}",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
                        Text(segment.optString("text").trim())
                    }}
                }}
            }else if(result!=null||error==null)Text(when(status){"queued"->"等待转写";"running"->"正在转写和区分说话人…";"awaiting_upload"->"上传完成后自动转写";"failed"->"转写失败，原始音频已保留。";else->"正在获取转写…"})
            if(status=="failed")TextButton(onClick={tasks.run{withContext(Dispatchers.IO){Api(target).request("POST","$path/retry",JSONObject())};result=null;refresh++}}){Text("重试转写")}
        }
    }}}
}
