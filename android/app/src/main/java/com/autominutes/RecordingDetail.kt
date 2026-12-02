@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.autominutes

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun RecordingDetail(entry: Entry,repo: Repository,audio: AudioPlayer,tasks: UiTasks,onRemoved: ()->Unit) {
    val context=LocalContext.current
    var menu by remember {mutableStateOf(false)}
    var renaming by remember {mutableStateOf(false)}
    var title by remember(entry.id) { mutableStateOf(entry.title) }
    var uploadSheet by remember { mutableStateOf(false) }
    var withdrawing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Page {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(entry.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall);Box{IconButton(onClick={menu=true}){ActionGlyph("more","录音操作")};DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
            DropdownMenuItem(text={Text("重命名")},enabled=entry.isLocalOnly,onClick={menu=false;renaming=true})
            DropdownMenuItem(text={Text("导出原始音频")},enabled=!entry.localAudioRemoved,onClick={menu=false;tasks.run {exportOriginalAudio(context,repo,entry)}})
            DropdownMenuItem(text={Text("删除本地音频",color=MaterialTheme.colorScheme.error)},enabled=!entry.deletePending&&(entry.isLocalOnly||entry.audioVerified),onClick={menu=false;deleting=true})
        }}}
        Text("${entry.createdAt.take(10)} · ${formatTime(entry.durationMs)}",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        AudioControls(entry,audio,tasks)
        entry.error?.takeIf {!entry.audioVerified&&!entry.isLocalOnly}?.let {Text(it,color=MaterialTheme.colorScheme.error);TextButton(onClick={SyncWorker.enqueue(context,entry.id,true)}){Text("重试上传")}}
        if(entry.canUpload)Button(onClick={uploadSheet=true},modifier=Modifier.fillMaxWidth().heightIn(min=AppLayout.actionSlot)){Text("上传到组")}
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
    if(uploadSheet) GroupSelectionSheet(description="已选择 1 条录音",onDismiss={uploadSheet=false},onSelected={target->uploadSheet=false;tasks.run {withContext(Dispatchers.IO){val deliveryId=requestDelivery(context,repo,entry.id,target);SyncWorker.enqueue(context,deliveryId,true)};tasks.message("已加入上传队列。")}})
    if(withdrawing) AlertDialog(onDismissRequest={withdrawing=false},title={Text("撤回这次上传？")},text={Text("只撤回这次上传，本地音频和其他组的上传不受影响。")},confirmButton={TextButton(onClick={tasks.run {
        val destination=PairingStore(context,"destination-${entry.id}.enc").load() ?: error("上传凭证不存在")
        queueWithdrawal(context,destination,entry.remoteId,entry.id);withdrawing=false
    }}) {Text("撤回上传")}},dismissButton={TextButton(onClick={withdrawing=false}) {Text("取消")}})
    if(deleting) AlertDialog(onDismissRequest={deleting=false},title={Text("删除本地录音？")},text={Text("此操作只删除手机上的音频和记录，不删除接收方已保存的内容。")},confirmButton={TextButton(onClick={tasks.run {
        audio.stop()
        WorkManager.getInstance(context).cancelUniqueWork("sync-${entry.id}")
        withContext(Dispatchers.IO) { repo.remove(entry.id);PairingStore(context,"destination-${entry.id}.enc").clear() }
        deleting=false;onRemoved()
    }}) {Text("删除")}},dismissButton={TextButton(onClick={deleting=false}) {Text("保留")}})
}
