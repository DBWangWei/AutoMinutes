@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.autominutes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

@Composable fun Choice(label: String,value: String,options: List<Pair<String,String>>,changed: (String)->Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label,style=MaterialTheme.typography.labelMedium)
        Box {
            OutlinedButton(onClick={ expanded=true }) { Text(options.find { it.first==value }?.second ?: value.ifBlank { "Select" }) }
            DropdownMenu(expanded,onDismissRequest={ expanded=false }) { options.forEach { (id,title) -> DropdownMenuItem(text={ Text(title) },onClick={ changed(id);expanded=false }) } }
        }
    }
}

@Composable fun TranscriptScreen(entry: Entry,repo: Repository,audio: AudioPlayer,tasks: UiTasks,onRemoved: ()->Unit) {
    val context=LocalContext.current
    var kind by remember(entry.id) { mutableStateOf(if(entry.cleaned!=null) "cleaned" else "raw") }
    var choseKind by remember(entry.id) { mutableStateOf(false) }
    LaunchedEffect(entry.cleaned?.id) { if(!choseKind && entry.cleaned!=null) kind="cleaned" }
    var historyId by remember(entry.id) { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<Utterance?>(null) }
    var more by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var speakers by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val revision=entry.revisions.find { it.id==historyId } ?: if(kind=="cleaned") entry.cleaned else entry.raw
    fun queue(path: String,body: JSONObject=JSONObject()) {
        tasks.run { withContext(Dispatchers.IO) { repo.command(entry.id,path,body) };SyncWorker.enqueue(context,entry.id,true) }
    }
    Page {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(entry.title,style=MaterialTheme.typography.headlineSmall,modifier=Modifier.weight(1f))
            Box {
                TextButton(onClick={ more=true }) { Text("More") }
                DropdownMenu(more,onDismissRequest={ more=false }) {
                    DropdownMenuItem(text={ Text("History") },onClick={ history=true;more=false })
                    if(entry.kind=="meeting") DropdownMenuItem(text={ Text("Manage speakers") },onClick={ speakers=true;more=false })
                    if(entry.raw!=null) DropdownMenuItem(text={ Text("Regenerate cleaned transcript") },onClick={ queue("cleanup",JSONObject().put("rawRevisionId",entry.currentRawId));more=false })
                    if(!entry.isLocalOnly) DropdownMenuItem(text={ Text("Reprocess recording") },onClick={ queue("reprocess");more=false })
                    if(entry.status in setOf("queued","transcribing","diarizing","cleaning")) DropdownMenuItem(text={ Text("Cancel processing") },onClick={ queue("cancel");more=false })
                    if(entry.audioVerified && !entry.localAudioRemoved) DropdownMenuItem(text={ Text("Remove phone audio copy") },onClick={
                        tasks.run { audio.stop();withContext(Dispatchers.IO) { repo.removePhoneAudio(entry.id) };tasks.message("Phone audio removed. Transcripts and Mac audio are retained.") };more=false
                    })
                    DropdownMenuItem(text={ Text(if(entry.isLocalOnly) "Delete from phone…" else "Delete everywhere…") },onClick={ deleting=true;more=false })
                }
            }
        }
        Text("${if(entry.kind=="meeting") "Meeting" else "Voice memo"} · ${formatTime(entry.durationMs)} · ${entry.createdAt.take(10)}",style=MaterialTheme.typography.bodySmall)
        Text(if(entry.deletePending) "Deletion waiting for Mac" else statusLabel(entry.status),color=MaterialTheme.colorScheme.primary)
        if(entry.error!=null) Notice(entry.error)
        if(entry.pending.isNotEmpty()) Text("Changes waiting to sync: ${entry.pending.size}",style=MaterialTheme.typography.bodySmall)
        if(entry.conflict) {
            Notice("Your local edits are preserved. Choose whether to submit them over the newer Mac version or use the Mac version. Both remain in history.")
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick={ tasks.run { resolveConflict(repo,entry,true,PairingStore(context).load() ?: error("Pair your Mac first."));SyncWorker.enqueue(context,entry.id,true) } }) { Text("Keep local edits") }
                TextButton(onClick={ tasks.run { resolveConflict(repo,entry,false,PairingStore(context).load() ?: error("Pair your Mac first.")) } }) { Text("Use Mac version") }
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if(entry.isLocalOnly) Button(onClick={ tasks.run {
                withContext(Dispatchers.IO) { requestDelivery(context,repo,entry.id) }
                SyncWorker.enqueue(context,entry.id,true)
            } }) { Text("Upload to Mac") }
            else OutlinedButton(onClick={ if(entry.status in setOf("failed","cancelled") && entry.registered) queue("retry") else SyncWorker.enqueue(context,entry.id,true) }) { Text(if(entry.status in setOf("failed","cancelled")) "Retry" else "Check Mac") }
            if(entry.localAudioRemoved) TextButton(onClick={ tasks.run {
                val config=PairingStore(context).load() ?: error("Pair your Mac first.")
                withContext(Dispatchers.IO) { Api(config).download(entry.id,File(repo.directory(entry.id),"download.m4a"));repo.update(entry.id) { it.copy(localAudioRemoved=false) } }
                tasks.message("Audio is available on this phone again.")
            } }) { Text("Retrieve audio") }
            else TextButton(onClick={ tasks.run { audio.play(entry) } },enabled=entry.parts.isNotEmpty()) { Text("Play audio") }
            TextButton(onClick={ audio.stop() }) { Text("Stop") }
        }
        if(entry.isLocalOnly) {
            Notice("Saved only on this phone. Tap Upload to Mac when you want to share this recording with your server.")
            return@Page
        }
        TabRow(selectedTabIndex=if(kind=="cleaned") 0 else 1) {
            Tab(selected=kind=="cleaned",onClick={ choseKind=true;kind="cleaned";historyId=null },text={ Text("Cleaned") })
            Tab(selected=kind=="raw",onClick={ choseKind=true;kind="raw";historyId=null },text={ Text("Raw") })
        }
        if(historyId!=null) Notice("Viewing an earlier revision from ${revision?.createdAt?.take(19)}. Use History to restore a copy.")
        if(kind=="cleaned" && entry.needsUpdate) {
            Notice("Needs update: the raw transcript or speaker attribution has changed. Your cleaned edits are preserved.")
            TextButton(onClick={ queue("cleanup",JSONObject().put("rawRevisionId",entry.currentRawId)) }) { Text("Generate new cleaned revision") }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Button(onClick={ editing=!editing },enabled=revision!=null && historyId==null && !entry.deletePending) { Text(if(editing) "Done editing" else "Edit") }
            OutlinedButton(onClick={ sharing=true },enabled=revision!=null) { Text("Share") }
        }
        if(revision==null) Text(if(kind=="cleaned") "The cleaned transcript will appear after cleanup. Raw text remains available as soon as transcription finishes." else "Transcription will appear here after the Mac processes this recording.")
        revision?.utterances?.forEach { u ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text(formatTime(u.startMs),Modifier.clickable { tasks.run { audio.play(entry,u.startMs) } },color=MaterialTheme.colorScheme.primary)
                        if(entry.kind=="meeting") Text(u.speakerId?.let { id -> entry.speakers.find { it.id==id }?.name } ?: "Unassigned speaker",style=MaterialTheme.typography.labelLarge)
                    }
                    Text(u.text,style=MaterialTheme.typography.bodyLarge)
                    if(editing && historyId==null) TextButton(onClick={ edit=u }) { Text("Edit paragraph") }
                }
            }
        }
    }
    if(edit!=null && revision!=null) EditDialog(entry,edit!!,onDismiss={ edit=null },onSave={ text,speaker ->
        val selected=edit!!
        tasks.run {
            withContext(Dispatchers.IO) {
                if(revision.kind=="cleaned" && speaker!=selected.speakerId) entry.raw?.let { raw ->
                    repo.edit(entry.id,raw,raw.utterances.map { if(it.id==selected.id) it.copy(speakerId=speaker) else it })
                }
                val utterances=revision.utterances.map { if(it.id==selected.id) it.copy(text=text,speakerId=if(entry.kind=="memo") null else speaker) else it }
                repo.edit(entry.id,revision,utterances)
            }
            edit=null;historyId=null;SyncWorker.enqueue(context,entry.id,true)
        }
    })
    if(sharing && revision!=null) ShareDialog(entry,revision,tasks,onDismiss={ sharing=false })
    if(history) HistoryDialog(entry,onDismiss={ history=false },onOpen={ choseKind=true;historyId=it.id;kind=it.kind;editing=false;history=false },onRestore={ r ->
        tasks.run { withContext(Dispatchers.IO) { repo.edit(entry.id,r,r.utterances,"restore") };historyId=null;kind=r.kind;history=false;SyncWorker.enqueue(context,entry.id,true) }
    })
    if(speakers) SpeakersDialog(entry,tasks,onDismiss={ speakers=false },onSubmit={ body ->
        tasks.run {
            withContext(Dispatchers.IO) {
                repo.command(entry.id,"speakers",body)
                if(body.getString("operation")=="rename") repo.update(entry.id) { e -> e.copy(speakers=e.speakers.map { if(it.id==body.getString("speakerId")) it.copy(name=body.getString("name")) else it }) }
            }
            speakers=false;SyncWorker.enqueue(context,entry.id,true);tasks.message("Speaker correction queued for the Mac.")
        }
    })
    if(deleting) AlertDialog(onDismissRequest={ deleting=false },title={ Text(if(entry.isLocalOnly) "Delete from phone?" else "Delete everywhere?") },text={ Text(if(entry.isLocalOnly) "Delete this local recording and its audio from this phone." else "Delete this recording, audio, and all transcript revisions from the phone and paired Mac. If the Mac is unavailable, deletion waits to sync.") },confirmButton={ TextButton(onClick={ tasks.run {
        audio.stop();withContext(Dispatchers.IO) {
            if(entry.isLocalOnly) repo.remove(entry.id)
            else repo.update(entry.id) { it.copy(deletePending=true) }
        }
        if(!entry.isLocalOnly) SyncWorker.enqueue(context,entry.id,true)
        deleting=false;onRemoved()
    } }) { Text(if(entry.isLocalOnly) "Delete from phone" else "Delete everywhere") } },dismissButton={ TextButton(onClick={ deleting=false }) { Text("Cancel") } })
}

private suspend fun resolveConflict(repo: Repository,entry: Entry,keep: Boolean,pairing: Pairing) = withContext(Dispatchers.IO) {
    val remote=Api(pairing).request("GET","/v1/entries/${entry.id}")
    repo.update(entry.id) { it.resolveSyncConflict(remote,keep) }
}

@Composable private fun EditDialog(entry: Entry,u: Utterance,onDismiss: ()->Unit,onSave: (String,String?)->Unit) {
    var text by remember(u.id) { mutableStateOf(u.text) };var speaker by remember(u.id) { mutableStateOf(u.speakerId) }
    AlertDialog(onDismissRequest=onDismiss,title={ Text("Edit paragraph · ${formatTime(u.startMs)}") },text={
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(entry.kind=="meeting") Choice("Speaker",speaker.orEmpty(),listOf("" to "Unassigned")+entry.speakers.map { it.id to it.name }) { speaker=it.ifEmpty { null } }
            OutlinedTextField(text,onValueChange={ text=it.take(100000) },label={ Text("Transcript") },minLines=3,maxLines=10,modifier=Modifier.fillMaxWidth())
            Text("The timestamp stays linked to the original audio.",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={ TextButton(onClick={ onSave(text,speaker) }) { Text("Save edits") } },dismissButton={ TextButton(onClick=onDismiss) { Text("Cancel") } })
}

@Composable private fun HistoryDialog(entry: Entry,onDismiss: ()->Unit,onOpen: (Revision)->Unit,onRestore: (Revision)->Unit) {
    AlertDialog(onDismissRequest=onDismiss,title={ Text("Transcript history") },text={
        Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(entry.revisions.isEmpty()) Text("No transcript revisions yet.")
            entry.revisions.asReversed().forEach { r ->
                Column {
                    Text("${r.kind.replaceFirstChar { it.uppercase() }} · ${r.origin}",style=MaterialTheme.typography.titleSmall)
                    Text(r.createdAt.take(19),style=MaterialTheme.typography.bodySmall)
                    Row { TextButton(onClick={ onOpen(r) }) { Text("Open") };TextButton(onClick={ onRestore(r) }) { Text("Restore as new") } }
                }
            }
        }
    },confirmButton={ TextButton(onClick=onDismiss) { Text("Close") } })
}

@Composable private fun ShareDialog(entry: Entry,r: Revision,tasks: UiTasks,onDismiss: ()->Unit) {
    val context=LocalContext.current
    var format by remember { mutableStateOf("pdf") };var timestamps by remember { mutableStateOf(true) };var speakers by remember { mutableStateOf(true) }
    AlertDialog(onDismissRequest=onDismiss,title={ Text("Share ${r.kind} transcript") },text={
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Choice("Format",format,listOf("txt" to "Plain text","md" to "Markdown","pdf" to "PDF","html" to "HTML5 (offline)")) { format=it }
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) { Checkbox(timestamps,onCheckedChange={ timestamps=it });Text("Include timestamps") }
            if(entry.kind=="meeting") Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) { Checkbox(speakers,onCheckedChange={ speakers=it });Text("Include speaker names") }
            Text("Exports are a snapshot of this revision.",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={ TextButton(onClick={ tasks.run { val result=withContext(Dispatchers.IO) { ShareExport.create(context,entry,r,format,timestamps,speakers) };ShareExport.share(context,result.first,result.second);onDismiss() } }) { Text("Share") } },dismissButton={ TextButton(onClick=onDismiss) { Text("Cancel") } })
}

@Composable private fun SpeakersDialog(entry: Entry,tasks: UiTasks,onDismiss: ()->Unit,onSubmit: (JSONObject)->Unit) {
    var operation by remember { mutableStateOf("rename") };var speaker by remember { mutableStateOf(entry.speakers.firstOrNull()?.id.orEmpty()) }
    var target by remember { mutableStateOf(entry.speakers.lastOrNull()?.id.orEmpty()) };var name by remember { mutableStateOf("") }
    var selection by remember { mutableStateOf(setOf<String>()) }
    AlertDialog(onDismissRequest=onDismiss,title={ Text("Manage speakers") },text={
        Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(entry.speakers.isEmpty()) Text("Speaker labels will appear after speaker recognition finishes on the Mac.")
            else {
                Choice("Action",operation,listOf("rename" to "Rename","merge" to "Merge two speakers","split" to "Split selected utterances")) { operation=it;selection=emptySet() }
                Choice("Speaker",speaker,entry.speakers.map { it.id to it.name }) { speaker=it;selection=emptySet() }
                if(operation=="merge") Choice("Merge into",target,entry.speakers.filterNot { it.id==speaker }.map { it.id to it.name }) { target=it }
                else OutlinedTextField(name,onValueChange={ name=it.take(100) },label={ Text(if(operation=="rename") "New name" else "New speaker name") })
                if(operation=="split") entry.raw?.utterances?.filter { it.speakerId==speaker }?.forEach { u ->
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(u.id in selection,onCheckedChange={ checked -> selection=if(checked) selection+u.id else selection-u.id })
                        Text("${formatTime(u.startMs)} ${u.text.take(90)}",style=MaterialTheme.typography.bodySmall)
                    }
                }
                Text("Renaming updates both transcript views. Attribution changes create a raw revision and mark cleanup as needing an update.",style=MaterialTheme.typography.bodySmall)
            }
        }
    },confirmButton={ TextButton(enabled=entry.speakers.isNotEmpty(),onClick={
        if(operation!="merge" && name.isBlank()) tasks.message("Enter a speaker name.")
        else if(operation=="merge" && (target==speaker || target.isBlank())) tasks.message("Choose a different speaker to merge into.")
        else if(operation=="split" && selection.isEmpty()) tasks.message("Select at least one utterance.")
        else {
            val body=JSONObject().put("requestId",newId()).put("operation",operation).put("speakerId",speaker)
            when(operation) {
                "rename"->body.put("name",name)
                "merge"->body.put("targetId",target).put("baseRawId",entry.currentRawId)
                "split"->body.put("newName",name).put("utteranceIds",JSONArray(selection.toList())).put("baseRawId",entry.currentRawId)
            }
            onSubmit(body)
        }
    }) { Text("Save correction") } },dismissButton={ TextButton(onClick=onDismiss) { Text("Cancel") } })
}
