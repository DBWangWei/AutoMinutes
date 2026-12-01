package com.autominutes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
    LaunchedEffect(id,refresh){
        while(true){
            try{
                val value=withContext(Dispatchers.IO){Api(target).request("GET",path)}
                result=value;error=null
                if(value.optString("status") in setOf("ready","failed"))break
            }catch(e:Exception){
                if(e is kotlinx.coroutines.CancellationException)throw e
                error=if(e is ApiException&&e.code in setOf(401,403,404,410))"此上传已撤回或无权访问。" else "暂时无法连接服务器。"
                if(e is ApiException&&e.code in setOf(401,403,404,410))break
            }
            delay(5000)
        }
    }
    AlertDialog(onDismissRequest=onDismiss,title={Text("转写文字")},text={
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("自动转写；说话人编号仅在本条录音内有效，可能存在识别错误。",style=MaterialTheme.typography.bodySmall)
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            val status=result?.optString("status")
            if(status=="ready"){
                result?.optString("speakerError")?.takeIf{it.isNotBlank()&&it!="null"}?.let{Text(it)}
                val segments=result?.optJSONArray("segments")?.objects().orEmpty()
                if(segments.isEmpty())Text("未识别到可转写的语音。")
                SelectionContainer { LazyColumn(Modifier.fillMaxWidth().heightIn(max=440.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    items(segments){segment->Column{
                        Text("${formatTime((segment.optDouble("start")*1000).toLong())} · ${segment.stringOrNull("speaker") ?: "未区分说话人"}",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)
                        Text(segment.optString("text").trim())
                    }}
                }}
            }else Text(when(status){"queued"->"等待转写";"running"->"正在转写和区分说话人…";"awaiting_upload"->"上传完成后自动转写";"failed"->"转写失败，原始音频已保留。";else->"正在获取转写…"})
            if(status=="failed")TextButton(onClick={tasks.run{withContext(Dispatchers.IO){Api(target).request("POST","$path/retry",JSONObject())};result=null;refresh++}}){Text("重试转写")}
        }
    },confirmButton={TextButton(onClick=onDismiss){Text("关闭")}})
}
