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
    var title by remember(entry.id) { mutableStateOf(entry.title) }
    var uploadSheet by remember { mutableStateOf(false) }
    var withdrawing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Page {
        Heading(entry.title)
        Text("${entry.createdAt.take(10)} · ${formatTime(entry.durationMs)}",style=MaterialTheme.typography.bodyMedium)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(if(entry.audioVerified) "已上传" else statusLabel(entry.status),style=MaterialTheme.typography.titleMedium)
                Text(if(entry.isLocalOnly) "本地音频 · 上传目标在下方选择" else "接收方：${entry.destinationName ?: "已配对服务器"}")
                if(entry.uploadRequested && !entry.audioVerified) Text("已接收 ${entry.receivedParts.size} / ${entry.parts.size} 段")
                entry.error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            }
        }
        AudioControls(entry,audio,tasks)
        TextButton(enabled=!entry.localAudioRemoved,onClick={tasks.run {exportOriginalAudio(context,repo,entry)}}) {Text("导出原始音频")}
        if(entry.parts.size>1) Text("此录音包含 ${entry.parts.size} 个原始片段，将按顺序一起导出。",style=MaterialTheme.typography.bodySmall)
        if(entry.isLocalOnly) {
            OutlinedTextField(title,{title=it.take(300)},label={Text("录音名称")},modifier=Modifier.fillMaxWidth())
            TextButton(onClick={ tasks.run { withContext(Dispatchers.IO) { repo.update(entry.id) { it.copy(title=title.ifBlank { "录音" }) } } } }) { Text("保存名称") }
            Text("音频仅保存在手机上。点击上传后才会交给接收方。")

        } else if(!entry.audioVerified) {
            Button(onClick={ SyncWorker.enqueue(context,entry.id,true) }) { Text("重试上传") }
        }
        if(entry.canUpload) Button(onClick={uploadSheet=true},modifier=Modifier.fillMaxWidth().height(50.dp)) {Text("选择组并上传")}
        if(entry.destinationId!=null && entry.destinationId!="direct" && !entry.isLocalOnly) {
            TextButton(enabled=!entry.deletePending,onClick={withdrawing=true}) { Text(if(entry.deletePending) "等待服务器删除" else "撤回上传") }
        }
        TextButton(enabled=!entry.deletePending && (entry.isLocalOnly || entry.audioVerified),onClick={ deleting=true }) { Text("删除手机上的录音") }
        if(!entry.isLocalOnly && !entry.audioVerified) Text("上传完成后可删除本地副本。",style=MaterialTheme.typography.bodySmall)
    }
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
