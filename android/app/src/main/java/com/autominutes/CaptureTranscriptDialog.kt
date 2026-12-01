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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable fun CaptureTranscriptDialog(target:Pairing,id:String,tasks:UiTasks,onDismiss:()->Unit) {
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
    AlertDialog(onDismissRequest=onDismiss,title={Text("转写文字")},text={
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("文字稿可能包含人工或 Agent 修订，请对照原始音频核实。",style=MaterialTheme.typography.bodySmall)
            if(updated)Text("文字稿已更新",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            val status=result?.optString("status")
            if(status=="ready"){
                result?.optString("speakerError")?.takeIf{it.isNotBlank()&&it!="null"}?.let{Text(it)}
                val segments=result?.optJSONArray("segments")?.objects().orEmpty()
                if(segments.isEmpty())Text("未识别到可转写的语音。")
                SelectionContainer { LazyColumn(Modifier.fillMaxWidth().heightIn(max=440.dp),state=listState,verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    items(segments){segment->Column{
                        Text("${formatTime((segment.optDouble("start")*1000).toLong())} · ${segment.stringOrNull("speaker") ?: "未区分说话人"}",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
                        Text(segment.optString("text").trim())
                    }}
                }}
            }else if(result!=null||error==null)Text(when(status){"queued"->"等待转写";"running"->"正在转写和区分说话人…";"awaiting_upload"->"上传完成后自动转写";"failed"->"转写失败，原始音频已保留。";else->"正在获取转写…"})
            if(status=="failed")TextButton(onClick={tasks.run{withContext(Dispatchers.IO){Api(target).request("POST","$path/retry",JSONObject())};result=null;refresh++}}){Text("重试转写")}
        }
    },dismissButton={TextButton(onClick={refresh++}){Text("刷新")}},confirmButton={TextButton(onClick=onDismiss){Text("关闭")}})
}
