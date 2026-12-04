package com.autominutes

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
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

@Composable fun UploadHistoryScreen(entries:List<Entry>,repo:Repository,tasks:UiTasks,group:Pairing?=null,onAdd:(()->Unit)?=null, toolbar:(@Composable (() -> Unit, Boolean) -> Unit)?=null) {
    val context=LocalContext.current;val groups=remember(group?.token) {group?.let {listOf(it)} ?: GroupMemberships(context).all()}
    var remote by remember {mutableStateOf(groups.flatMap{g->cachedHistory(context,g).map{UploadRow(g,it)}})}
    var busy by remember {mutableStateOf(false)};var message by remember {mutableStateOf("")};var tick by remember {mutableIntStateOf(0)}
    var transcript by remember {mutableStateOf<UploadRow?>(null)}
    var menu by remember {mutableStateOf<String?>(null)};var withdrawing by remember {mutableStateOf<UploadRow?>(null)};var details by remember {mutableStateOf<UploadRow?>(null)}
    suspend fun refresh(){
        busy=true;var failures=0
        val result=withContext(Dispatchers.IO){groups.flatMap{group->val records=try{Api(group).request("GET","/v1/spaces/members/me/captures").getJSONArray("captures").also{saveHistory(context,group,it)}.objects()}catch(e:Exception){if(e is kotlinx.coroutines.CancellationException)throw e;failures++;cachedHistory(context,group)};records.map{UploadRow(group,it)}}}
        remote=result;message=if(failures>0)"暂时无法连接此组，已显示上次的上传记录。" else "";busy=false;tick++
    }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){while(true){refresh();delay(if(entries.any {!it.isLocalOnly&&!it.audioVerified})5000L else 30000L)}}}
    val localRows=entries.filter{!it.isLocalOnly&&it.destinationId!=null&&it.destinationId!="direct"}.mapNotNull {entry->PairingStore(context,"destination-${entry.id}.enc").load()?.let{target->UploadRow(target,JSONObject().put("id",entry.remoteId).put("title",entry.title).put("createdAt",entry.createdAt).put("status",if(entry.audioVerified)"received" else "uploading"),entry)}}
    val rows=(remote.map{row->row.copy(local=entries.find{it.remoteId==row.id})}+localRows.filter{local->remote.none{it.id==local.id}}).sortedByDescending{it.record.optString("createdAt")}
    fun pending(row:UploadRow):Boolean {tick;return row.local?.deletePending==true||PairingStore(context,"withdraw-${row.id}.enc").load()!=null}
    fun label(row:UploadRow):String=when{pending(row)->"等待撤回";row.record.optString("status")=="deleted"->"已撤回";row.record.optString("status")=="received"||row.local?.audioVerified==true->"已上传";row.local?.error!=null->"待重试";else->"上传中"}
    val visible=rows.filter{(group==null||it.target.token==group.token)}
    val historyScroll = rememberLazyListState()
    transcript?.let { row ->
        BackHandler { transcript = null }
        CaptureTranscriptScreen(row.target, row.id, tasks, title = row.record.optString("title"), local = row.local) {
            transcript = null
        }
        return
    }
    var addHeight by remember { mutableIntStateOf(0) }
    val addClearance = if (onAdd == null) 0.dp else with(LocalDensity.current) { addHeight.toDp() + 40.dp }
    fun tone(status:String)=when(status){"已上传"->ChipTone.Blue;"上传中"->ChipTone.Blue;"待重试"->ChipTone.Fail;else->ChipTone.Local}
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            toolbar?.invoke({ tasks.run { refresh() } }, busy)
            LazyColumn(Modifier.weight(1f), state = historyScroll, contentPadding = PaddingValues(bottom = addClearance + 16.dp)) {
                item {
                    Column(Modifier.padding(horizontal = Am.gutter).padding(top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        group?.groupParents()?.takeIf(String::isNotBlank)?.let { Text(it, fontSize = 12.sp, color = Am.muted) }
                        Text(group?.groupTitle() ?: "我的上传", fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = Am.ink)
                        group?.let {
                            val joined = it.memberStatus == "joined"
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 2.dp)) {
                                Text(when (it.memberStatus) { "joined" -> "● 已加入"; "left" -> "● 已退出"; "closed" -> "● 已关闭"; else -> "● ${it.memberStatus}" },
                                    fontSize = 12.sp, color = if (joined) Am.ok else Am.muted)
                                Text(listOfNotNull(it.teacherName, if (joined) "老师能看到你交到这里的录音" else null).joinToString(" · "), fontSize = 12.sp, color = Am.muted)
                            }
                        }
                    }
                }
                if (message.isNotBlank()) item { Banner(message, null) }
                item { val active = visible.count { label(it) != "已撤回" }
                    SectionLabel(if (group != null) "我交到这里的录音 · $active" else "上传记录 · $active") }
                if (visible.isEmpty()) item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = Am.gutter), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("还没有交过录音", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Am.ink)
                        Text(if (onAdd != null) "点下方按钮，从手机里选录音或导入文件。" else "上传后的录音会出现在这里。", fontSize = 13.sp, color = Am.muted)
                    }
                }
                items(visible, key = { it.id }) { row ->
                    val status = label(row)
                    Row(Modifier.fillMaxWidth().clickable(enabled = status != "已撤回", onClickLabel = "打开录音") { transcript = row }
                        .heightIn(min = 64.dp).padding(start = Am.gutter, end = 4.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(displayTitle(row.record.optString("title")), fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold,
                                color = if (status == "已撤回") Am.muted else Am.ink, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text(listOfNotNull(shortDate(row.record.optString("createdAt")).let { if (isAutoTitle(row.record.optString("title"))) it.substringBefore(" ") else it }, row.local?.durationMs?.takeIf { it > 0 }?.let(::formatTime),
                                if (group == null) row.target.groupTitle() else null).joinToString(" · "), fontSize = 12.sp, color = Am.muted, maxLines = 1)
                        }
                        StatusChip(status, tone(status))
                        Box {
                            IconButton(modifier = Modifier.size(AppLayout.actionSlot), onClick = { menu = row.id }) { Glyph("more", Am.muted, 20.dp, "录音操作") }
                            DropdownMenu(expanded = menu == row.id, onDismissRequest = { menu = null }) {
                                if (status != "已撤回") DropdownMenuItem(text = { Text("打开文字稿") }, onClick = { menu = null; transcript = row })
                                DropdownMenuItem(text = { Text("上传详情") }, onClick = { menu = null; details = row })
                                if (status == "待重试" && row.local != null) DropdownMenuItem(text = { Text("重试上传") }, onClick = { menu = null; SyncWorker.enqueue(context, row.local.id, true) })
                                if (status != "已撤回") DropdownMenuItem(text = { Text(if (pending(row)) "重试撤回" else "从组里撤回", color = Am.danger) }, onClick = { menu = null; withdrawing = row })
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(start = Am.gutter), color = Am.line)
                }
            }
        }
        if (onAdd != null) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).onSizeChanged { addHeight = it.height }
                .shadow(10.dp, RoundedCornerShape(28.dp), ambientColor = Am.blue, spotColor = Am.blue)
                .clip(RoundedCornerShape(28.dp)).background(Am.blue).clickable(onClickLabel = "交录音到这个组", onClick = onAdd)
                .heightIn(min = 52.dp).padding(horizontal = 22.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glyph("plus", androidx.compose.ui.graphics.Color.White, 18.dp)
                Text("交录音到这个组", color = androidx.compose.ui.graphics.Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    details?.let{row->AlertDialog(onDismissRequest={details=null},title={Text("上传详情")},text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)){Text(row.record.optString("title"));Text("目标组：${row.target.groupLabel()}");Text("状态：${label(row)}");row.local?.error?.let{Text(it,color=MaterialTheme.colorScheme.error)};Text(if(row.local!=null&&!row.local.localAudioRemoved)"手机上仍有原始音频。" else "此记录来自服务器上传历史。")}},confirmButton={TextButton(onClick={details=null}){Text("关闭")}})}
    withdrawing?.let{row->AlertDialog(onDismissRequest={withdrawing=null},title={Text("从组里撤回？")},text={Text("老师将看不到这条录音。手机上的原始音频会保留，之后可以重新上传。没网时会等联网后再撤回。")},confirmButton={TextButton(onClick={tasks.run{val local=repo.entries.value.firstOrNull{it.remoteId==row.id};check(local?.isDraft!=true){"请先结束录音，再撤回上传。"};queueWithdrawal(context,row.target,row.id,local?.id);withdrawing=null;tick++;tasks.message("已请求撤回，完成后会更新记录。")}}){Text("撤回",color=Am.danger)}},dismissButton={TextButton(onClick={withdrawing=null}){Text("取消")}})}
}
