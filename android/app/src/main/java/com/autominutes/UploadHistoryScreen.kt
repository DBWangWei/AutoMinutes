package com.autominutes

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private fun historyFile(context:Context,group:Pairing)=AtomicFile(File(context.filesDir,"history-${java.security.MessageDigest.getInstance("SHA-256").digest(group.token.toByteArray()).joinToString(""){"%02x".format(it)}}.json"))
private fun cachedHistory(context:Context,group:Pairing):List<JSONObject> = runCatching{JSONArray(historyFile(context,group).openRead().bufferedReader().use{it.readText()}).objects()}.getOrDefault(emptyList())
private fun saveHistory(context:Context,group:Pairing,records:JSONArray){val file=historyFile(context,group);val stream=file.startWrite();try{stream.write(records.toString().toByteArray());file.finishWrite(stream)}catch(e:Exception){file.failWrite(stream);throw e}}
private data class UploadRow(val target:Pairing,val record:JSONObject,val local:Entry?=null) {val id get()=record.getString("id")}

@Composable fun UploadHistoryScreen(entries:List<Entry>,repo:Repository,tasks:UiTasks,group:Pairing?=null,onAdd:(()->Unit)?=null) {
    val context=LocalContext.current;val groups=remember(group?.token) {group?.let {listOf(it)} ?: GroupMemberships(context).all()}
    var remote by remember {mutableStateOf(groups.flatMap{g->cachedHistory(context,g).map{UploadRow(g,it)}})}
    var filter by remember {mutableStateOf("全部")};var busy by remember {mutableStateOf(false)};var message by remember {mutableStateOf("")};var tick by remember {mutableIntStateOf(0)}
    var transcript by remember {mutableStateOf<UploadRow?>(null)}
    var menu by remember {mutableStateOf<String?>(null)};var withdrawing by remember {mutableStateOf<UploadRow?>(null)};var details by remember {mutableStateOf<UploadRow?>(null)}
    suspend fun refresh(){
        busy=true;var failures=0
        val result=withContext(Dispatchers.IO){groups.flatMap{group->val records=try{Api(group).request("GET","/v1/spaces/members/me/captures").getJSONArray("captures").also{saveHistory(context,group,it)}.objects()}catch(e:Exception){if(e is kotlinx.coroutines.CancellationException)throw e;failures++;cachedHistory(context,group)};records.map{UploadRow(group,it)}}}
        remote=result;message=if(failures>0)"部分组暂时无法连接，显示已有上传记录。" else "";busy=false;tick++
    }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){while(true){refresh();delay(if(entries.any {!it.isLocalOnly&&!it.audioVerified})5000L else 30000L)}}}
    val localRows=entries.filter{!it.isLocalOnly&&it.destinationId!=null&&it.destinationId!="direct"}.mapNotNull {entry->PairingStore(context,"destination-${entry.id}.enc").load()?.let{target->UploadRow(target,JSONObject().put("id",entry.remoteId).put("title",entry.title).put("createdAt",entry.createdAt).put("status",if(entry.audioVerified)"received" else "uploading"),entry)}}
    val rows=(remote.map{row->row.copy(local=entries.find{it.remoteId==row.id})}+localRows.filter{local->remote.none{it.id==local.id}}).sortedByDescending{it.record.optString("createdAt")}
    fun pending(row:UploadRow):Boolean {tick;return row.local?.deletePending==true||PairingStore(context,"withdraw-${row.id}.enc").load()!=null}
    fun label(row:UploadRow):String=when{pending(row)->"等待撤回";row.record.optString("status")=="deleted"->"已撤回";row.record.optString("status")=="received"||row.local?.audioVerified==true->"已上传";row.local?.error!=null->"待重试";else->"上传中"}
    val visible=rows.filter{(group==null||it.target.token==group.token)&&(filter=="全部"||label(it)==filter)}
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal=24.dp).padding(top=8.dp,bottom=16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Text(group?.groupTitle() ?: "我的上传",modifier=Modifier.weight(1f),fontSize=24.sp,lineHeight=30.sp,fontWeight=FontWeight.SemiBold);TextButton(enabled=!busy,onClick={tasks.run{refresh()}}){Text(if(busy)"刷新中…" else "刷新")}}
            if(group!=null){group.teacherName?.let {Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)};if(onAdd!=null)Button(onClick=onAdd,shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth().height(48.dp)){Text("＋ 添加音频")}}
            if(group!=null)Text("我上传到此组的音频",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(group==null)Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf("全部","上传中","已上传","待重试","已撤回").forEach{value->FilterChip(selected=filter==value,onClick={filter=value},label={Text(value)})}}
            if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=24.dp)) {
            if(visible.isEmpty())item{Column(Modifier.fillMaxWidth().padding(vertical=50.dp),horizontalAlignment=Alignment.CenterHorizontally){Text("暂无${if(filter=="全部")"" else filter}记录",style=MaterialTheme.typography.titleMedium);Text("选择本地录音并上传后，会出现在这里。",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}}
            items(visible,key={it.id}){row->
                val status=label(row)
                Column(Modifier.fillMaxWidth().clickable {if(status!="已撤回")transcript=row}.padding(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){Text(row.record.optString("title"),style=MaterialTheme.typography.titleMedium);Text(runCatching {java.time.OffsetDateTime.parse(row.record.optString("createdAt")).atZoneSameInstant(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MM月dd日 HH:mm"))}.getOrDefault(row.record.optString("createdAt").take(16)),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)};Box{IconButton(modifier=Modifier.size(AppLayout.actionSlot),onClick={menu=row.id}){ActionGlyph("more","录音操作")};DropdownMenu(expanded=menu==row.id,onDismissRequest={menu=null}){
                        if(status!="已撤回")DropdownMenuItem(text={Text("查看转写文字")},onClick={menu=null;transcript=row})
                        DropdownMenuItem(text={Text("查看上传详情")},onClick={menu=null;details=row})
                        if(status=="待重试"&&row.local!=null)DropdownMenuItem(text={Text("重试上传")},onClick={menu=null;SyncWorker.enqueue(context,row.local.id,true)})
                        if(status!="已撤回")DropdownMenuItem(text={Text(if(pending(row))"重试撤回" else "撤回上传",color=MaterialTheme.colorScheme.error)},onClick={menu=null;withdrawing=row})
                    }}}
                    if(group==null)Text(row.target.groupTitle(),style=MaterialTheme.typography.bodyMedium)
                    if(group==null&&row.target.groupParents().isNotBlank())Text(row.target.groupParents(),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    if(status!="已上传")Text(status,style=MaterialTheme.typography.labelLarge,color=if(status in setOf("已撤回","等待撤回"))MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                    if(status=="上传中")LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
                    if(status=="已撤回")Text(if(row.local!=null&&!row.local.localAudioRemoved)"本地音频保留" else "服务器副本已撤回",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                };HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
    transcript?.let{row->CaptureTranscriptDialog(row.target,row.id,tasks,title=row.record.optString("title"),local=row.local){transcript=null}}
    details?.let{row->AlertDialog(onDismissRequest={details=null},title={Text("上传详情")},text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)){Text(row.record.optString("title"));Text("目标组：${row.target.groupLabel()}");Text("状态：${label(row)}");row.local?.error?.let{Text(it,color=MaterialTheme.colorScheme.error)};Text(if(row.local!=null&&!row.local.localAudioRemoved)"手机上仍有原始音频。" else "此记录来自服务器上传历史。")}},confirmButton={TextButton(onClick={details=null}){Text("关闭")}})}
    withdrawing?.let{row->AlertDialog(onDismissRequest={withdrawing=null},title={Text("撤回这次上传？")},text={Text("服务器上的这份音频将被删除。手机原始音频保留，之后可重新选择组上传。离线时会等待网络恢复。")},confirmButton={TextButton(onClick={tasks.run{val local=repo.entries.value.firstOrNull{it.remoteId==row.id};check(local?.isDraft!=true){"请先结束录音，再撤回上传。"};queueWithdrawal(context,row.target,row.id,local?.id);withdrawing=null;tick++;tasks.message("已请求撤回，完成后会更新记录。")}}){Text("撤回上传")}},dismissButton={TextButton(onClick={withdrawing=null}){Text("取消")}})}
}
