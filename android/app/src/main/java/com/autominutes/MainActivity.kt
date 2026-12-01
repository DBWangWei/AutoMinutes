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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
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
            MaterialTheme(colorScheme=lightColorScheme(primary=Color(0xFF245B68),onPrimary=Color.White,secondary=Color(0xFF556779),background=Color(0xFFF4F6F8),surface=Color.White,surfaceVariant=Color(0xFFEAF0F3),primaryContainer=Color(0xFFD9EDF0),secondaryContainer=Color(0xFFE7EDF4))) {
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
    var liveUpload by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope();val snack=remember { SnackbarHostState() };val tasks=remember(scope) { UiTasks(scope,snack) }
    val audio=remember { AudioPlayer(context).also { it.onError=tasks::message } }
    DisposableEffect(Unit) { onDispose { audio.stop() } }
    LaunchedEffect(Unit) { RecordingService.recover(context);entries.filterNot { it.isDraft || it.isLocalOnly }.forEach { SyncWorker.enqueue(context,it.id) } }
    LaunchedEffect(incomingUri) { if(incomingUri!=null) { selected=null;tab="Settings" } }
    val draft=entries.firstOrNull { it.isDraft }
    LaunchedEffect(draft?.id,draft?.status,capture.stopping) {
        if(draft?.status=="review" && !capture.stopping && tab=="Record") selected=draft.id
    }
    LaunchedEffect(selected,tab) { audio.stop() }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if(granted[Manifest.permission.RECORD_AUDIO]==true || ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) {
            runCatching { RecordingService.start(context,liveUpload) }.onFailure { tasks.message(it.message ?: "Could not start recording.") }
        } else tasks.message("Microphone permission is needed to record.")
    }
    fun start() {
        val wanted=buildList { add(Manifest.permission.RECORD_AUDIO);if(Build.VERSION.SDK_INT>=33) add(Manifest.permission.POST_NOTIFICATIONS) }
        if(wanted.any { ContextCompat.checkSelfPermission(context,it)!=PackageManager.PERMISSION_GRANTED }) permissions.launch(wanted.toTypedArray())
        else runCatching { RecordingService.start(context,liveUpload) }.onFailure { tasks.message(it.message ?: "Could not start recording.") }
    }
    Scaffold(topBar={ TopAppBar(title={ Text("AutoMinutes") },actions={ if(selected!=null) TextButton(onClick={ selected=null }) { Text("返回") } }) },
        bottomBar={ NavigationBar { listOf("Record","Recordings","Settings").forEach { name -> NavigationBarItem(selected=tab==name && selected==null,onClick={ selected=null;tab=name },icon={ NavGlyph(name) },label={ Text(when(name) { "Record"->"录音";"Recordings"->"记录";else->"组" }) }) } } },
        snackbarHost={ SnackbarHost(snack) }) { padding ->
        Box(Modifier.padding(padding)) {
            val entry=entries.find { it.id==selected }
            when {
                entry!=null && entry.status=="review" -> ReviewScreen(entry,repo,audio,tasks,onSaved={ selected=it })
                entry!=null -> RecordingDetail(entry,repo,audio,tasks,onRemoved={ selected=null })
                tab=="Record" -> RecorderScreen(draft,capture,repo,tasks,onStart={ start() },onReview={ selected=it },liveUpload=liveUpload,onLiveChange={ liveUpload=it })
                tab=="Recordings" -> LibraryScreen(entries,repo,tasks,onOpen={ id ->
                    if(entries.find { it.id==id }?.status in setOf("recording","paused")) { selected=null;tab="Record" }
                    else selected=id
                })
                else -> SettingsScreen(incomingUri,entries,tasks)
            }
        }
    }
}

@Composable private fun RecorderScreen(draft: Entry?,capture: CaptureState,repo: Repository,tasks: UiTasks,onStart: ()->Unit,onReview: (String)->Unit,liveUpload: Boolean,onLiveChange: (Boolean)->Unit) {
    val context=LocalContext.current
    val target=PairingStore(context,"space.enc").load()
    val active=capture.id?.let(repo::get)
    Page {
        Text("留下讨论，让想法继续",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
        Heading(if(capture.id!=null) if(capture.paused) "已暂停" else "正在聆听" else "开始一段记录")
        Text("组会、课堂，或随时出现的想法。",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Card(Modifier.fillMaxWidth(),shape=RoundedCornerShape(28.dp),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
            Column(Modifier.fillMaxWidth().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(20.dp)) {
                Text(if(capture.id!=null) "录音时长" else "准备就绪",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Text(formatTime(capture.elapsedMs),style=MaterialTheme.typography.displayLarge,fontWeight=FontWeight.Light)
                if(capture.id!=null) {
                    AudioLevelMeter(level=capture.level,paused=capture.paused)
                    Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick={ RecordingService.action(context,RecordingService.PAUSE) },enabled=!capture.stopping) { Text(if(capture.paused) "继续" else "暂停") }
                        Button(onClick={ RecordingService.action(context,RecordingService.STOP) },enabled=!capture.stopping) { Text(if(capture.stopping) "正在保存…" else "结束录音") }
                    }
                    Text(if(active?.liveUpload==true) "在线上传 · ${active.receivedParts.size} 段已接收" else "仅在手机保存",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                    active?.error?.let { Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
                } else if(draft!=null) {
                    Text("有一段录音等待保存")
                    Button(onClick={ onReview(draft.id) }) { Text("查看录音") }
                } else {
                    Button(onClick=onStart,shape=CircleShape,contentPadding=PaddingValues(0.dp),modifier=Modifier.size(104.dp)) { RecordGlyph() }
                    Text("点击开始录音",style=MaterialTheme.typography.labelLarge)
                }
            }
        }
        if(capture.id==null && draft==null) {
            GroupTargetPicker()
            OutlinedCard(Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp)) {
                Row(Modifier.padding(18.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text("边录边传",style=MaterialTheme.typography.titleMedium)
                        Text(if(target!=null) "上传到上方选择的组" else "在组页面加入后开启",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked=liveUpload && target!=null,onCheckedChange=onLiveChange,enabled=target!=null)
                }
            }
            Text(if(liveUpload && target!=null) "音频分段发送到接收空间，断网后自动补传。" else "默认保存在手机。结束后，你可以选择哪些录音上传。",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("支持锁屏录音 · 单次最长 2 小时",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun ReviewScreen(entry: Entry,repo: Repository,audio: AudioPlayer,tasks: UiTasks,onSaved: (String)->Unit) {
    val context=LocalContext.current
    var title by remember(entry.id) { mutableStateOf(entry.title) }
    var discard by remember { mutableStateOf(false) }
    Page {
        Heading("保存录音")
        entry.error?.let { Notice(it) }
        OutlinedTextField(title,onValueChange={ title=it.take(300) },label={ Text("录音名称") },modifier=Modifier.fillMaxWidth())
        Text("${formatTime(entry.durationMs)} · ${"%.1f".format(entry.parts.sumOf { it.sizeBytes }/1000000.0)} MB")
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick={ tasks.run { audio.play(entry) } },enabled=entry.parts.isNotEmpty()) { Text("播放") }
            TextButton(onClick={ audio.stop() }) { Text("停止播放") }
        }
        Text("先保存在手机，再从记录列表选择上传。",style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick={ discard=true }) { Text("放弃") }
            Button(onClick={ tasks.run {
                audio.stop();withContext(Dispatchers.IO) { repo.saveDraft(entry.id,title,repo.get(entry.id)?.kind=="meeting") }
                onSaved(entry.id)
            } },enabled=entry.parts.isNotEmpty()) { Text("保存在手机") }
        }
    }
    if(discard) AlertDialog(onDismissRequest={ discard=false },title={ Text("放弃这段录音？") },text={ Text("这会删除手机上尚未保存的音频。") },confirmButton={ TextButton(onClick={ tasks.run { audio.stop();withContext(Dispatchers.IO) { repo.remove(entry.id) };discard=false;onSaved("") } }) { Text("放弃") } },dismissButton={ TextButton(onClick={ discard=false }) { Text("保留录音") } })
}

@Composable private fun LibraryScreen(entries: List<Entry>,repo: Repository,tasks: UiTasks,onOpen: (String)->Unit) {
    val context=LocalContext.current
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) tasks.run {
            val id=withContext(Dispatchers.IO) { importAudio(context,repo,uri) }
            onOpen(id)
        }
    }
    var selected by remember { mutableStateOf(setOf<String>()) }
    val chosen=entries.filter { it.isLocalOnly && it.id in selected }
    Page {
        Heading("我的录音")
        OutlinedButton(onClick={importer.launch(arrayOf("audio/*"))}) {Text("导入音频")}
        if(entries.any { it.isLocalOnly }) {
            GroupTargetPicker()
            Text("只有你选择的录音会上传。")
            Button(onClick={
                val ids=chosen.map { it.id }
                val destination=PairingStore(context,"space.enc").load()
                tasks.run {
                    withContext(Dispatchers.IO) { ids.forEach { requestDelivery(context,repo,it,destination) } }
                    ids.forEach { SyncWorker.enqueue(context,it,true) }
                    selected=selected-ids.toSet()
                }
            },enabled=chosen.isNotEmpty()) { Text("上传所选（${chosen.size}）") }
        }
        if(entries.isEmpty()) Text("还没有录音。录下讨论后，它们会出现在这里。")
        entries.forEach { entry ->
            Card(onClick={ onOpen(entry.id) },modifier=Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text(entry.title,style=MaterialTheme.typography.titleMedium)
                    if(entry.isLocalOnly) Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(entry.id in selected,onCheckedChange={ checked ->
                            selected=if(checked) selected+entry.id else selected-entry.id
                        })
                        Text("选择上传")
                    }
                    Text("${formatTime(entry.durationMs)} · ${entry.createdAt.take(10)}",style=MaterialTheme.typography.bodySmall)
                    Text(if(entry.deletePending) "Deletion queued" else statusLabel(entry.status),color=MaterialTheme.colorScheme.primary)
                    if(entry.pending.isNotEmpty()) Text("${entry.pending.size} change(s) waiting to sync",style=MaterialTheme.typography.bodySmall)
                    if(entry.conflict) Text("Revision conflict · local edits preserved")
                }
            }
        }
    }
}

fun statusLabel(status: String): String = when(status) {
    "draft","recording","paused","review"->"待保存"
    "local_only"->"仅在手机"
    "waiting_upload"->"等待上传"
    "received"->"已上传 · 音频已接收"
    "queued"->"已上传 · 等待处理"
    "transcribing"->"已上传 · 转写中"
    "diarizing"->"已上传 · 处理中"
    "cleaning"->"已上传 · 整理中"
    "ready"->"Ready"
    "failed"->"服务器处理失败"
    "cancelled"->"服务器处理已取消"
    else->status
}

@Composable private fun SettingsScreen(incomingUri: String?,entries: List<Entry>,tasks: UiTasks) {
    val context=LocalContext.current
    val store=remember { PairingStore(context) }
    var pairing by remember { mutableStateOf(store.load()) }
    var link by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(incomingUri) { if(incomingUri?.startsWith("autominutes://pair")==true) { link=incomingUri;expanded=true } }
    Page {
        Heading("组与上传")
        Text("加入多个组，按需选择上传目标。",color=MaterialTheme.colorScheme.onSurfaceVariant)
        SpaceConnectionCard(incomingUri,tasks)
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                TextButton(onClick={expanded=!expanded}) { Text(if(expanded) "收起直接连接" else "直接连接 Mac / 服务器") }
                if(expanded) {
                    Text("适用于个人接收服务。接收空间已连接时，新的上传优先发往空间。",style=MaterialTheme.typography.bodySmall)
                    pairing?.let { config ->
                        Text("已连接 · ${config.host}")
                        Row {
                            TextButton(onClick={ tasks.run { withContext(Dispatchers.IO) { Api(config).request("GET","/health") };tasks.message("连接正常") } }) { Text("检查连接") }
                            TextButton(onClick={store.clear();pairing=null}) {Text("断开")}
                        }
                    } ?: run {
                        OutlinedTextField(link,{link=it},label={Text("配对链接")},maxLines=2,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
                        Button(enabled=!busy && link.isNotBlank(),onClick={tasks.run {
                            busy=true
                            try {
                                val config=withContext(Dispatchers.IO) { Api.pair(link).also(store::save) }
                                pairing=config;link=""
                                entries.filterNot { it.isDraft || it.isLocalOnly }.forEach { SyncWorker.enqueue(context,it.id) }
                            } finally {busy=false}
                        }}) {Text(if(busy) "连接中…" else "连接")}
                    }
                }
            }
        }
        Text("音频保留在手机。上传完成后，接收方可读取原始音频，转写与分析由服务端处理。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
