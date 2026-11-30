@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.autominutes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity: ComponentActivity() {
    private val pairingUri=MutableStateFlow<String?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pairingUri.value=intent?.dataString
        setContent {
            val uri by pairingUri.collectAsStateWithLifecycle()
            MaterialTheme(colorScheme=lightColorScheme(primary=Color(0xFF24634D),secondary=Color(0xFF63766B),background=Color(0xFFF6F5F0),surface=Color(0xFFFFFEFA))) {
                AutoMinutes(uri)
            }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent);setIntent(intent);pairingUri.value=intent.dataString }
}

class UiTasks(private val scope: CoroutineScope,private val snack: SnackbarHostState) {
    fun run(action: suspend () -> Unit) { scope.launch { try { action() } catch(e: Exception) { snack.showSnackbar(e.message ?: "Something went wrong.") } } }
    fun message(message: String) { scope.launch { snack.showSnackbar(message) } }
}

@Composable fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp),content=content)
}
@Composable fun Heading(text: String) { Text(text,style=MaterialTheme.typography.headlineMedium) }
@Composable fun Notice(text: String) { Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.secondaryContainer)) { Text(text,Modifier.padding(16.dp)) } }
@Composable fun MultipleSpeakers(checked: Boolean,changed: (Boolean)->Unit) {
    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) { Checkbox(checked,onCheckedChange=changed);Column { Text("Multiple speakers");Text("Leave off for a personal voice memo",style=MaterialTheme.typography.bodySmall) } }
}

@Composable fun AutoMinutes(incomingUri: String?) {
    val context=LocalContext.current
    val repo=remember { Repository.get(context) }
    val entries by repo.entries.collectAsStateWithLifecycle()
    val capture by RecordingService.state.collectAsStateWithLifecycle()
    var tab by remember { mutableStateOf("Record") }
    var selected by remember { mutableStateOf<String?>(null) }
    val scope=rememberCoroutineScope();val snack=remember { SnackbarHostState() };val tasks=remember(scope) { UiTasks(scope,snack) }
    val audio=remember { AudioPlayer(context).also { it.onError=tasks::message } }
    DisposableEffect(Unit) { onDispose { audio.stop() } }
    LaunchedEffect(Unit) { RecordingService.recover(context);entries.filterNot { it.isDraft }.forEach { SyncWorker.enqueue(context,it.id) } }
    LaunchedEffect(incomingUri) { if(incomingUri!=null) { selected=null;tab="Settings" } }
    val draft=entries.firstOrNull { it.isDraft }
    LaunchedEffect(draft?.id,draft?.status,capture.stopping) {
        if(draft?.status=="review" && !capture.stopping && tab=="Record") selected=draft.id
    }
    LaunchedEffect(selected,tab) { audio.stop() }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if(granted[Manifest.permission.RECORD_AUDIO]==true || ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) {
            runCatching { RecordingService.start(context) }.onFailure { tasks.message(it.message ?: "Could not start recording.") }
        } else tasks.message("Microphone permission is needed to record.")
    }
    fun start() {
        val wanted=buildList { add(Manifest.permission.RECORD_AUDIO);if(Build.VERSION.SDK_INT>=33) add(Manifest.permission.POST_NOTIFICATIONS) }
        if(wanted.any { ContextCompat.checkSelfPermission(context,it)!=PackageManager.PERMISSION_GRANTED }) permissions.launch(wanted.toTypedArray())
        else runCatching { RecordingService.start(context) }.onFailure { tasks.message(it.message ?: "Could not start recording.") }
    }
    Scaffold(topBar={ TopAppBar(title={ Text("AutoMinutes") },actions={ if(selected!=null) TextButton(onClick={ selected=null }) { Text("Back") } }) },
        bottomBar={ NavigationBar { listOf("Record","Recordings","Settings").forEach { name -> NavigationBarItem(selected=tab==name && selected==null,onClick={ selected=null;tab=name },icon={ Text(when(name) { "Record"->"●";"Recordings"->"▤";else->"⚙" }) },label={ Text(name) }) } } },
        snackbarHost={ SnackbarHost(snack) }) { padding ->
        Box(Modifier.padding(padding)) {
            val entry=entries.find { it.id==selected }
            when {
                entry!=null && entry.status=="review" -> ReviewScreen(entry,repo,audio,tasks,onSaved={ selected=it })
                entry!=null -> TranscriptScreen(entry,repo,audio,tasks,onRemoved={ selected=null })
                tab=="Record" -> RecorderScreen(draft,capture,repo,tasks,onStart={ start() },onReview={ selected=it })
                tab=="Recordings" -> LibraryScreen(entries,onOpen={ id ->
                    if(entries.find { it.id==id }?.status in setOf("recording","paused")) { selected=null;tab="Record" }
                    else selected=id
                })
                else -> SettingsScreen(incomingUri,entries,tasks)
            }
        }
    }
}

@Composable private fun RecorderScreen(draft: Entry?,capture: CaptureState,repo: Repository,tasks: UiTasks,onStart: ()->Unit,onReview: (String)->Unit) {
    val context=LocalContext.current
    val paired=remember { PairingStore(context).load()!=null }
    Page {
        Heading(if(capture.id!=null) if(capture.paused) "Paused" else "Recording" else "Ready when you are")
        Text(if(paired) "Mac paired · recordings process after saving" else "Record now. Pair your Mac in Settings to process later.",style=MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(30.dp))
        Text(formatTime(capture.elapsedMs),style=MaterialTheme.typography.displayLarge)
        if(capture.id!=null) {
            LinearProgressIndicator(progress={ capture.level.coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
            val active=repo.get(capture.id)
            MultipleSpeakers(active?.kind=="meeting") { multiple -> tasks.run { withContext(Dispatchers.IO) { repo.update(capture.id) { it.copy(kind=if(multiple) "meeting" else "memo") } } } }
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick={ RecordingService.action(context,RecordingService.PAUSE) },enabled=!capture.stopping) { Text(if(capture.paused) "Resume" else "Pause") }
                Button(onClick={ RecordingService.action(context,RecordingService.STOP) },enabled=!capture.stopping) { Text(if(capture.stopping) "Saving audio…" else "Stop") }
            }
            Text("Audio stays on this phone while recording. Up to 2 hours.",style=MaterialTheme.typography.bodySmall)
        } else if(draft!=null) {
            Notice("You have an unsaved recording to review.")
            Button(onClick={ onReview(draft.id) }) { Text("Review recording") }
        } else {
            Button(onClick=onStart,modifier=Modifier.fillMaxWidth().height(72.dp)) { Text("Record",style=MaterialTheme.typography.headlineSmall) }
            Text("Microphone recording continues when the screen is off. Stop whenever you are ready to review and save.")
            Text("One person by default. You can select Multiple speakers if someone joins.",style=MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable private fun ReviewScreen(entry: Entry,repo: Repository,audio: AudioPlayer,tasks: UiTasks,onSaved: (String)->Unit) {
    val context=LocalContext.current
    var title by remember(entry.id) { mutableStateOf(entry.title) }
    var discard by remember { mutableStateOf(false) }
    Page {
        Heading("Review recording")
        entry.error?.let { Notice(it) }
        OutlinedTextField(title,onValueChange={ title=it.take(300) },label={ Text("Title") },modifier=Modifier.fillMaxWidth())
        Text("${formatTime(entry.durationMs)} · ${"%.1f".format(entry.parts.sumOf { it.sizeBytes }/1000000.0)} MB")
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick={ tasks.run { audio.play(entry) } },enabled=entry.parts.isNotEmpty()) { Text("Play") }
            TextButton(onClick={ audio.stop() }) { Text("Stop playback") }
        }
        MultipleSpeakers(entry.kind=="meeting") { multiple -> tasks.run { withContext(Dispatchers.IO) { repo.update(entry.id) { it.copy(kind=if(multiple) "meeting" else "memo") } } } }
        Text("Save as ${if(entry.kind=="meeting") "Meeting" else "Voice memo"}")
        Text("Save queues transcription and cleanup. If your Mac is unavailable, the audio stays safely on your phone.",style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick={ discard=true }) { Text("Discard") }
            Button(onClick={ tasks.run {
                audio.stop();withContext(Dispatchers.IO) { repo.saveDraft(entry.id,title,repo.get(entry.id)?.kind=="meeting") }
                SyncWorker.enqueue(context,entry.id);onSaved(entry.id)
            } },enabled=entry.parts.isNotEmpty()) { Text("Save") }
        }
    }
    if(discard) AlertDialog(onDismissRequest={ discard=false },title={ Text("Discard this recording?") },text={ Text("This removes the unsaved audio from this phone.") },confirmButton={ TextButton(onClick={ tasks.run { audio.stop();withContext(Dispatchers.IO) { repo.remove(entry.id) };discard=false;onSaved("") } }) { Text("Discard") } },dismissButton={ TextButton(onClick={ discard=false }) { Text("Keep recording") } })
}

@Composable private fun LibraryScreen(entries: List<Entry>,onOpen: (String)->Unit) {
    Page {
        Heading("Recordings")
        if(entries.isEmpty()) Text("Your saved meetings and voice memos will appear here.")
        entries.forEach { entry ->
            Card(onClick={ onOpen(entry.id) },modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text(entry.title,style=MaterialTheme.typography.titleMedium)
                    Text("${if(entry.kind=="meeting") "Meeting" else "Voice memo"} · ${formatTime(entry.durationMs)} · ${entry.createdAt.take(10)}",style=MaterialTheme.typography.bodySmall)
                    Text(if(entry.deletePending) "Deletion queued" else statusLabel(entry.status),color=MaterialTheme.colorScheme.primary)
                    if(entry.pending.isNotEmpty()) Text("${entry.pending.size} change(s) waiting to sync",style=MaterialTheme.typography.bodySmall)
                    if(entry.conflict) Text("Revision conflict · local edits preserved")
                }
            }
        }
    }
}

fun statusLabel(status: String): String = when(status) {
    "draft","recording","paused","review"->"Unsaved recording"
    "waiting_upload"->"Waiting to transfer to Mac"
    "queued"->"Queued on Mac"
    "transcribing"->"Transcribing"
    "diarizing"->"Identifying speakers"
    "cleaning"->"Cleaning transcript"
    "ready"->"Ready"
    "failed"->"Processing needs attention"
    "cancelled"->"Processing cancelled"
    else->status
}

@Composable private fun SettingsScreen(incomingUri: String?,entries: List<Entry>,tasks: UiTasks) {
    val context=LocalContext.current
    val store=remember { PairingStore(context) }
    var pairing by remember { mutableStateOf(store.load()) }
    var link by remember { mutableStateOf(incomingUri.orEmpty()) }
    var status by remember { mutableStateOf("Not checked") }
    var capabilities by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(incomingUri) { if(incomingUri!=null) link=incomingUri }
    Page {
        Heading("Your Mac")
        Text("Recordings are processed on your Mac over the same local network. The phone does not run speech or language models.")
        if(pairing==null) {
            Text("Start the AutoMinutes service on your Mac, then scan its QR code with your phone's camera or paste its pairing link here.")
            OutlinedTextField(link,onValueChange={ link=it },label={ Text("Pairing link") },visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
            Button(enabled=!busy && link.isNotBlank(),onClick={ tasks.run {
                busy=true
                try {
                    val config=withContext(Dispatchers.IO) { Api.pair(link) }
                    withContext(Dispatchers.IO) { store.save(config) };pairing=config;link="";status="Paired"
                    entries.filterNot { it.isDraft }.forEach { SyncWorker.enqueue(context,it.id) }
                    tasks.message("Mac paired. Saved recordings are queued.")
                } finally { busy=false }
            } }) { Text(if(busy) "Pairing…" else "Pair with Mac") }
        } else {
            Text("Paired Mac: ${pairing!!.host}:${pairing!!.port}")
            Text("Connection: $status")
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(onClick={ tasks.run {
                    try { capabilities=withContext(Dispatchers.IO) { Api(pairing!!).request("GET","/v1/capabilities") };status="Connected" }
                    catch(e: Exception) { status="Unavailable";throw e }
                } }) { Text("Check connection") }
                TextButton(onClick={ store.clear();pairing=null;capabilities=null;status="Not checked" }) { Text("Forget pairing") }
            }
        }
        capabilities?.let { c ->
            val transcription=c.optJSONObject("transcription");val diarization=c.optJSONObject("diarization");val cleanup=c.optJSONObject("cleanup")
            Notice("Speech recognition: ${if(transcription?.optBoolean("ready")==true) "Ready" else "Needs setup on Mac"}\nSpeaker recognition: ${if(diarization?.optBoolean("installed")==true) "Installed" else "Needs setup on Mac"}\nCleanup: ${if(cleanup?.optBoolean("local",true)==true) "Local Mac model" else "Online API selected on Mac"}\nCleanup model: ${cleanup?.optString("model").orEmpty()}")
        }
        HorizontalDivider()
        Text("Processing defaults",style=MaterialTheme.typography.titleMedium)
        Text("Whisper transcription and a local cleanup model. Online cleanup is an explicit setting on the Mac; failures never switch it on automatically.")
        Text("Audio stays on both devices until you remove it. Per-recording storage controls are under More.",style=MaterialTheme.typography.bodySmall)
        Text("AutoMinutes 0.1.0",style=MaterialTheme.typography.bodySmall)
    }
}
