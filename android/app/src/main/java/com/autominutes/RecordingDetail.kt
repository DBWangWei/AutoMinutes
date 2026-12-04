@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.autominutes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class RecordingTranscriptTarget(val group: Pairing, val captureId: String)

@Composable fun RecordingDetail(
    entry: Entry, entries: List<Entry>, repo: Repository, audio: AudioPlayer, tasks: UiTasks,
    onTranscript: (RecordingTranscriptTarget) -> Unit, onRemoved: ()->Unit
) {
    val context=LocalContext.current
    var menu by remember {mutableStateOf(false)}
    var renaming by remember {mutableStateOf(false)}
    var title by remember(entry.id) { mutableStateOf(entry.title) }
    var uploadSheet by remember { mutableStateOf(false) }
    var personalSheet by remember { mutableStateOf(false) }
    var withdrawing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val sourceId = entry.sourceRecordingId ?: entry.id
    val deliveries = entries.filter {
        (it.id == sourceId || it.sourceRecordingId == sourceId) &&
            it.destinationId != null && it.destinationId != "direct" &&
            !it.isLocalOnly && !it.deletePending && it.uploadRequested
    }.map { it.id to it.remoteId }
    var transcriptTargets by remember(entry.id) { mutableStateOf(emptyList<RecordingTranscriptTarget>()) }
    var transcriptStates by remember(entry.id) { mutableStateOf<Map<String,String>>(emptyMap()) }
    var selectedTranscript by remember(entry.id) { mutableStateOf<String?>(null) }
    var chooseTranscript by remember(entry.id) { mutableStateOf(false) }
    LaunchedEffect(deliveries) {
        transcriptTargets = withContext(Dispatchers.IO) {
            deliveries.mapNotNull { (id, captureId) ->
                PairingStore(context, "destination-$id.enc").load()?.let { RecordingTranscriptTarget(it, captureId) }
            }.distinctBy { it.captureId }
        }
    }
    LaunchedEffect(transcriptTargets) {
        transcriptStates=withContext(Dispatchers.IO) {
            transcriptTargets.associate { target ->
                val status=try {
                    val result=Api(target.group).request("GET","/v1/spaces/captures/${target.captureId}/transcript")
                    TranscriptCache(context,target.group,target.captureId).write(result)
                    when(result.optString("status")) {
                        "ready" -> "正式稿"
                        "live" -> "实时稿"
                        "failed" -> "转写失败"
                        "awaiting_upload" -> "等待上传"
                        else -> "正在转写"
                    }
                } catch(e: Exception) {
                    if(e is kotlinx.coroutines.CancellationException)throw e
                    if(TranscriptCache(context,target.group,target.captureId).read()!=null) "已缓存" else "等待连接"
                }
                target.captureId to status
            }
        }
    }
    val chosen=transcriptTargets.firstOrNull {it.captureId==selectedTranscript} ?: transcriptTargets.firstOrNull()
    val groupTargets=transcriptTargets.filter {it.group.spaceId?.startsWith("personal:")!=true}
    val actions: @Composable ()->Unit = {
        Box{IconButton(modifier=Modifier.size(AppLayout.actionSlot),onClick={menu=true}){Glyph("more",Am.ink,22.dp,"录音操作")};DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
            if(entry.canUpload && groupTargets.isNotEmpty()) DropdownMenuItem(text={Text("上传到其他组")},onClick={menu=false;uploadSheet=true})
            if(entry.isLocalOnly) DropdownMenuItem(text={Text("重命名")},onClick={menu=false;renaming=true})
            DropdownMenuItem(text={Text("导出原始音频")},enabled=!entry.localAudioRemoved,onClick={menu=false;tasks.run {exportOriginalAudio(context,repo,entry)}})
            if(transcriptTargets.any { it.group.spaceId?.startsWith("personal:")==true }) DropdownMenuItem(
                text={Text("删除个人云端副本",color=Am.danger)},onClick={menu=false;withdrawing=true})
            DropdownMenuItem(text={Text("删除手机上的录音",color=Am.danger)},enabled=!entry.deletePending,onClick={menu=false;deleting=true})
        }}
    }
    val scopes: @Composable ()->Unit = {
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            if(groupTargets.isEmpty()) StatusChip(if(transcriptTargets.isEmpty())"仅手机" else "仅自己可见",ChipTone.Local)
            groupTargets.take(3).forEach {StatusChip(it.group.groupTitle(),ChipTone.Blue)}
            if(groupTargets.size>3) StatusChip("+${groupTargets.size-3}",ChipTone.Blue,dot=false)
        }
    }
    val (uploadText,uploadTone)=entry.uploadChip(entries.filter {(it.id==sourceId||it.sourceRecordingId==sourceId)&&it.destinationId!=null&&it.destinationId!="direct"&&!it.isLocalOnly&&it.uploadRequested&&it.destinationId?.startsWith("personal:")!=true})
    if(chosen!=null) {
        CaptureTranscriptScreen(chosen.group,chosen.captureId,tasks,title=displayTitle(entry.title),local=entry,
            showToolbar=false,titleActions=actions,scopeRow=scopes,
            scopeOptions=if(transcriptTargets.size>1) transcriptTargets.map {it.captureId to if(it.group.spaceId?.startsWith("personal:")==true)"个人" else it.group.groupTitle()} else emptyList(),
            onScope={selectedTranscript=it},onDismiss={})
    } else Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=Am.gutter),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top) {
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                    Text(displayTitle(entry.title),fontSize=21.sp,lineHeight=28.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
                    Text("${shortDate(entry.createdAt)} · ${formatTime(entry.durationMs)}",fontSize=12.sp,color=Am.muted,style=MaterialTheme.typography.labelMedium.copy(fontFeatureSettings="tnum"))
                }
                actions()
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {StatusChip(uploadText,uploadTone)}
            if(!entry.localAudioRemoved) PlayerBar(entry,audio,tasks)
            entry.error?.takeIf {!entry.audioVerified&&!entry.isLocalOnly}?.let {
                Banner("上传没有完成：$it","重试"){SyncWorker.enqueue(context,entry.id,true)}
            }
            HorizontalDivider(Modifier.padding(top=8.dp),color=Am.line)
            Text("文字稿",fontSize=17.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
            Column(Modifier.fillMaxWidth().border(1.dp,Am.lineStrong,RoundedCornerShape(12.dp)).padding(20.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("还没有文字稿",fontSize=15.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
                Text(if(entry.isDraft||entry.status in setOf("uploading","waiting_upload"))"上传完成后，服务器会自动生成带说话人的正式稿。"
                    else "可以上传到服务器转写。只有你自己能看到，不会交到任何组。",fontSize=13.sp,color=Am.muted,textAlign=TextAlign.Center)
                if(entry.canUpload&&entry.isLocalOnly) SecondaryButton("生成文字稿",onClick={personalSheet=true},modifier=Modifier.padding(top=6.dp))
            }
            Spacer(Modifier.height(16.dp))
        }
        if(entry.canUpload&&entry.isLocalOnly) Dock { PrimaryButton("上传到组",onClick={uploadSheet=true}) }
    }
    if (chooseTranscript) ModalBottomSheet(
        onDismissRequest = { chooseTranscript = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = AppLayout.pageInset).padding(bottom = 16.dp)) {
            Text("选择文字稿", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(transcriptTargets, key = { it.captureId }) { target ->
                    val subtitle = target.group.groupSubtitle(transcriptTargets.map { it.group })
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = AppLayout.actionSlot).clickable {
                            chooseTranscript = false
                            selectedTranscript=target.captureId
                        }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(target.group.groupTitle(), style = MaterialTheme.typography.titleMedium)
                            Text(transcriptStates[target.captureId] ?: "等待上传",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        ActionGlyph("next")
                    }
                }
            }
        }
    }
    if(renaming)AlertDialog(
        onDismissRequest={renaming=false}, title={Text("重命名")},
        text={OutlinedTextField(title,{title=it.take(300)},singleLine=true)},
        confirmButton={TextButton(onClick={tasks.run {
            withContext(Dispatchers.IO){repo.update(entry.id){it.copy(title=title.ifBlank {"录音"})}}
            renaming=false
        }}){Text("保存")}},
        dismissButton={TextButton(onClick={renaming=false}){Text("取消")}}
    )
    if(personalSheet) PersonalTranscriptionDialog(entry,repo,tasks){personalSheet=false}
    if(uploadSheet) GroupSelectionSheet(description="已选择 1 条录音",onDismiss={uploadSheet=false},onSelected={target->uploadSheet=false;tasks.run {withContext(Dispatchers.IO){val deliveryId=requestDelivery(context,repo,entry.id,target);SyncWorker.enqueue(context,deliveryId,true)};tasks.message("已加入上传队列。")}})
    if(withdrawing) AlertDialog(onDismissRequest={withdrawing=false},title={Text("删除个人云端副本？")},text={Text("删除服务器上的个人音频和文字稿，本地音频及组内上传不受影响。")},confirmButton={TextButton(onClick={tasks.run {
        val target=transcriptTargets.firstOrNull {it.group.spaceId?.startsWith("personal:")==true} ?: error("个人副本不存在")
        val delivery=entries.firstOrNull {it.remoteId==target.captureId} ?: error("本地上传记录不存在")
        queueWithdrawal(context,target.group,target.captureId,delivery.id);withdrawing=false
    }}) {Text("删除云端副本")}},dismissButton={TextButton(onClick={withdrawing=false}) {Text("取消")}})
    if(deleting) {
        val unfinished=entries.any {(it.id==sourceId||it.sourceRecordingId==sourceId)&&it.registered&&!it.audioVerified&&!it.isLocalOnly}
        val delivered=entries.any {(it.id==sourceId||it.sourceRecordingId==sourceId)&&it.audioVerified&&it.destinationId?.startsWith("personal:")!=true}
        AlertDialog(onDismissRequest={deleting=false},title={Text("删除手机上的录音？")},text={Text(listOfNotNull(
            "这部手机上的音频会被删除，无法恢复。",
            if(delivered)"已经交到组里的录音不受影响，老师仍能看到。" else null,
            if(unfinished)"没传完的上传会被取消，组里不会留下残缺的录音。" else null).joinToString("\n"))},
            confirmButton={TextButton(onClick={tasks.run {
                audio.stop()
                withContext(Dispatchers.IO) { deleteFromPhone(context,sourceId) }
                deleting=false;onRemoved();tasks.message("已从手机删除")
            }}) {Text("删除",color=Am.danger)}},dismissButton={TextButton(onClick={deleting=false}) {Text("取消")}})
    }
}
