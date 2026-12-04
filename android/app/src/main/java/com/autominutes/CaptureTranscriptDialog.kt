package com.autominutes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable fun CaptureTranscriptScreen(target:Pairing,id:String,tasks:UiTasks,title:String="音频详情",local:Entry?=null,showToolbar:Boolean=true,titleActions:@Composable ()->Unit={},scopeRow:(@Composable ()->Unit)?=null,scopeOptions:List<Pair<String,String>> =emptyList(),onScope:(String)->Unit={},onDismiss:()->Unit) {
    var seekTo by remember(id){mutableStateOf<Long?>(null)}
    val context=LocalContext.current
    val audio=remember(id){AudioPlayer(context).also {it.onError=tasks::message}}
    DisposableEffect(id){onDispose {audio.stop()}}
    var result by remember(target,id){mutableStateOf<JSONObject?>(null)}
    var pending by remember(target,id){mutableStateOf<JSONObject?>(null)}
    var error by remember(target,id){mutableStateOf<String?>(null)}
    var processing by remember(target,id){mutableStateOf<String?>(null)}
    var refresh by remember(target,id){mutableIntStateOf(0)}
    val path="/v1/spaces/captures/$id/transcript"
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val list=rememberLazyListState()
    val scope=rememberCoroutineScope()
    LaunchedEffect(target,id,refresh,lifecycle){
        val cache=TranscriptCache(context,target,id)
        if(result==null) result=withContext(Dispatchers.IO){cache.read()}
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            while(true){
                try{
                    val previous=pending ?: result
                    val suffix=if(previous?.has("updatedAt")==true) "?since=${previous.getDouble("updatedAt")}" else ""
                    val value=withContext(Dispatchers.IO){Api(target).request("GET",path+suffix)}
                    if(!value.optBoolean("unchanged")){
                        processing=value.optString("status")
                        withContext(Dispatchers.IO){cache.write(value)}
                        if(result!=null && value.optString("status")=="ready" &&
                            result?.optDouble("updatedAt")!=value.optDouble("updatedAt")) pending=value
                        else if(value.optString("status") in setOf("ready","live") || result==null) result=value
                    }
                    error=null
                }catch(e:Exception){
                    if(e is kotlinx.coroutines.CancellationException)throw e
                    val denied=e is ApiException&&e.code in setOf(401,403,404,410)
                    error=if(denied)"此上传已撤回或认证已失效。" else "暂时离线 · 显示上次同步的文字稿"
                    if(denied){result=null;pending=null;withContext(Dispatchers.IO){cache.clear()};break}
                }
                delay(if((pending ?: result)?.optString("status")=="ready")30000L else if(processing=="failed")30000L else 2000L)
            }
        }
    }
    val status=result?.optString("status")
    val segments=result?.optJSONArray("segments")?.objects().orEmpty()
    val speakers=segments.mapNotNull {it.stringOrNull("speaker")}.distinct().size
    val stateLine=listOfNotNull(
        when(status){"ready"->"正式稿";"live"->"实时稿";else->null},
        speakers.takeIf {it>1&&status=="ready"}?.let {"$it 位说话人"},
        when { error!=null&&segments.isNotEmpty() -> "离线 · 显示上次同步的内容"; status=="ready"&&pending==null -> "已同步"; else -> null }
    ).joinToString(" · ")
    Column(Modifier.fillMaxSize()) {
        if(showToolbar) DetailBar(target.groupTitle(),onBack=onDismiss){TextButton(onClick={refresh++}){Text("刷新")}}
        Box(Modifier.weight(1f)) {
        SelectionContainer {
            LazyColumn(state=list,modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(start=Am.gutter,end=Am.gutter,top=4.dp,bottom=24.dp),verticalArrangement=Arrangement.spacedBy(18.dp)) {
                item(key="header") {
                    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top) {
                            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                                Text(title,fontSize=21.sp,lineHeight=28.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
                                if(local!=null) Text("${shortDate(local.createdAt)} · ${formatTime(local.durationMs)}",fontSize=12.sp,color=Am.muted,
                                    style=MaterialTheme.typography.labelMedium.copy(fontFeatureSettings="tnum"))
                            }
                            titleActions()
                        }
                        if(!showToolbar) (scopeRow ?: {Row{StatusChip(target.groupTitle(),ChipTone.Blue)}})()
                        if(local!=null&&!local.localAudioRemoved) PlayerBar(local,audio,tasks,seekTo){seekTo=null}
                        HorizontalDivider(Modifier.padding(top=8.dp),color=Am.line)
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                            Text("文字稿",fontSize=17.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
                            Spacer(Modifier.weight(1f))
                            if(scopeOptions.size>1) ScopeSwitch(scopeOptions,id,onScope)
                        }
                        if(stateLine.isNotBlank()) Text(stateLine,fontSize=12.sp,color=Am.muted,modifier=Modifier.padding(top=0.dp))
                        if(error!=null&&segments.isEmpty()) Text(if(error!!.startsWith("暂时离线"))"联网后查看文字稿" else error!!,fontSize=14.sp,color=Am.danger)
                        if(processing=="failed") Row(Modifier.fillMaxWidth().background(Am.dangerSoft,RoundedCornerShape(10.dp)).padding(start=12.dp),verticalAlignment=Alignment.CenterVertically) {
                            Text("正式稿生成失败，原始音频已保留",Modifier.weight(1f),fontSize=13.sp,color=Am.danger)
                            TextButton(onClick={tasks.run {
                                withContext(Dispatchers.IO){Api(target).request("POST","$path/retry",JSONObject())}
                                processing="queued";refresh++
                            }}){Text("重试转写",color=Am.danger,fontWeight=FontWeight.SemiBold)}
                        }
                        result?.stringOrNull("speakerError")?.takeIf(String::isNotBlank)?.let{Text(it,fontSize=12.sp,color=Am.muted)}
                        if(segments.isEmpty()&&error==null&&processing!="failed") Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp),modifier=Modifier.padding(vertical=12.dp)) {
                            val waiting=status !in setOf("ready")
                            if(waiting) CircularProgressIndicator(Modifier.size(16.dp),strokeWidth=2.dp,color=Am.blue)
                            Text(when {
                                status=="ready" -> "这段录音里没有识别到语音。"
                                status=="live" -> "等待识别…"
                                status=="awaiting_upload" -> "上传完成后会自动转写"
                                status=="queued" -> "排队等待转写"
                                else -> "正在生成文字稿…"
                            },fontSize=14.sp,color=Am.muted)
                        }
                    }
                }
                itemsIndexed(segments,key={index,_->"segment-$index"}) {_,segment ->
                    val start=(segment.optDouble("start")*1000).toLong()
                    TranscriptTurn(segment.stringOrNull("speaker"),start,segment.optString("text").trim(),
                        onTime=if(local!=null&&!local.localAudioRemoved) ({seekTo=start}) else null)
                }
            }
        }
        }
        if(pending!=null||(status=="live"&&local?.isDraft!=true)) Column(Modifier.fillMaxWidth()) {
            HorizontalDivider(color=Am.line)
            Row(Modifier.fillMaxWidth().background(if(pending!=null)Am.blueSoft else Color.White).heightIn(min=52.dp).padding(start=Am.gutter,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(if(pending!=null) (if(status=="live")"正式稿已就绪" else "文字稿有更新") else "正式稿生成中，完成后可切换",
                    Modifier.weight(1f),fontSize=14.sp,color=if(pending!=null)Am.blueInk else Am.muted,fontWeight=if(pending!=null)FontWeight.SemiBold else FontWeight.Normal)
            if(pending!=null) TextButton(onClick={
                val visible=list.layoutInfo.visibleItemsInfo.firstOrNull {it.key.toString().startsWith("segment-")}
                val oldIndex=visible?.key?.toString()?.removePrefix("segment-")?.toIntOrNull()
                val anchor=oldIndex?.let {segments.getOrNull(it)?.optDouble("start")}
                val offset=if(visible?.index==list.firstVisibleItemIndex)list.firstVisibleItemScrollOffset else 0
                val fresh=pending
                result=fresh;pending=null
                if(anchor!=null) scope.launch {
                    val rows=fresh?.optJSONArray("segments")?.objects().orEmpty()
                    val match=rows.indices.minByOrNull {kotlin.math.abs(rows[it].optDouble("start")-anchor)}
                    if(match!=null)list.scrollToItem(match+1,offset)
                }
            }){Text(if(status=="live")"切换到正式稿" else "更新",color=Am.blueInk,fontWeight=FontWeight.SemiBold)}
        }
        }
    }
}

@Composable private fun ScopeSwitch(options: List<Pair<String,String>>, current: String, onPick: (String)->Unit) {
    Row(Modifier.background(Am.panel,RoundedCornerShape(8.dp)).padding(2.dp),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
        options.forEach { (key,label) ->
            val on=key==current
            Box(Modifier.background(if(on)Color.White else Color.Transparent,RoundedCornerShape(6.dp)).clickable(role=androidx.compose.ui.semantics.Role.Tab){onPick(key)}
                .heightIn(min=32.dp).widthIn(max=120.dp).padding(horizontal=10.dp),contentAlignment=Alignment.Center) {
                Text(label,fontSize=12.sp,color=if(on)Am.ink else Am.muted,fontWeight=if(on)FontWeight.SemiBold else FontWeight.Normal,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}
