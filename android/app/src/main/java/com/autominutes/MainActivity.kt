@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.autominutes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity: ComponentActivity() {
    private val incoming=MutableStateFlow<String?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState);incoming.value=intent?.dataString
        setContent {
            val uri by incoming.collectAsStateWithLifecycle()
            MaterialTheme(colorScheme=lightColorScheme(primary=Color(0xFF365EDB),onPrimary=Color.White,background=Color.White,surface=Color.White,
                onSurface=Color(0xFF202938),onSurfaceVariant=Color(0xFF687385),surfaceVariant=Color(0xFFF3F5F8),outlineVariant=Color(0xFFE7EBF1),
                primaryContainer=Color(0xFFE4EBFF),secondaryContainer=Color(0xFFE4EBFF)),shapes=Shapes(small=RoundedCornerShape(8.dp),medium=RoundedCornerShape(12.dp),large=RoundedCornerShape(20.dp))) {AutoMinutes(uri){incoming.value=null}}
        }
    }
    override fun onNewIntent(intent: Intent){super.onNewIntent(intent);setIntent(intent);incoming.value=intent.dataString}
}
class UiTasks(private val scope: CoroutineScope,private val snack: SnackbarHostState) {
    fun run(action: suspend ()->Unit){scope.launch {try{action()}catch(e: Exception){snack.showSnackbar(e.message?:"操作未完成，请重试。")}}}
    fun message(value: String){scope.launch {snack.showSnackbar(value)}}
}
@Composable fun Page(content: @Composable ColumnScope.()->Unit){Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),verticalArrangement=Arrangement.spacedBy(18.dp),content=content)}
@Composable fun Heading(text: String){Text(text,style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold)}
@Composable fun Notice(text: String){Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=RoundedCornerShape(8.dp)){Text(text,Modifier.padding(14.dp),style=MaterialTheme.typography.bodyMedium)}}
@Composable fun MultipleSpeakers(checked: Boolean,changed:(Boolean)->Unit){Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked,changed);Text("多人录音")}}

@Composable fun AutoMinutes(incomingUri: String?,onInvitationConsumed:()->Unit) {
    val context=LocalContext.current;val repo=remember {Repository.get(context)}
    val entries by repo.entries.collectAsStateWithLifecycle();val capture by RecordingService.state.collectAsStateWithLifecycle()
    var tab by remember {mutableStateOf("recordings")};var selected by remember {mutableStateOf<String?>(null)}
    var showCapture by remember {mutableStateOf(false)};var recordingOptions by remember {mutableStateOf(false)};var liveDestination by remember {mutableStateOf(false)}
    var pendingTarget by remember {mutableStateOf<Pairing?>(null)};var pendingLive by remember {mutableStateOf(false)}
    val snack=remember {SnackbarHostState()};val scope=rememberCoroutineScope();val tasks=remember {UiTasks(scope,snack)}
    val audio=remember {AudioPlayer(context).also {it.onError=tasks::message}}
    DisposableEffect(Unit){onDispose {audio.stop()}}
    LaunchedEffect(Unit){RecordingService.recover(context);entries.filterNot {it.isDraft||it.isLocalOnly}.forEach {SyncWorker.enqueue(context,it.id)}}
    LaunchedEffect(incomingUri){if(incomingUri!=null){tab="groups";selected=null;showCapture=false}}
    LaunchedEffect(selected,tab,showCapture){audio.stop()}
    LaunchedEffect(capture.id,capture.stopping){if(showCapture&&capture.id==null){entries.firstOrNull {it.status=="review"}?.let {selected=it.id};showCapture=false}}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){result ->
        if(result[Manifest.permission.RECORD_AUDIO]==true||ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED){RecordingService.start(context,pendingLive,pendingTarget);showCapture=true}else tasks.message("请允许麦克风权限后开始录音。")
    }
    fun start(target: Pairing?){
        pendingTarget=target;pendingLive=target!=null;recordingOptions=false;liveDestination=false;selected=null
        val wanted=buildList {add(Manifest.permission.RECORD_AUDIO);if(Build.VERSION.SDK_INT>=33)add(Manifest.permission.POST_NOTIFICATIONS)}
        if(wanted.any {ContextCompat.checkSelfPermission(context,it)!=PackageManager.PERMISSION_GRANTED})permission.launch(wanted.toTypedArray())
        else {RecordingService.start(context,pendingLive,pendingTarget);showCapture=true}
    }
    BackHandler(enabled=selected!=null||showCapture){selected=null;showCapture=false}
    Scaffold(containerColor=MaterialTheme.colorScheme.background,
        topBar={if(selected!=null||showCapture)TopAppBar(title={Text(if(showCapture) "录音" else "录音详情",style=MaterialTheme.typography.titleMedium)},navigationIcon={TextButton(onClick={selected=null;showCapture=false}){Text("‹ 返回")}})},
        bottomBar={if(!showCapture)NavigationBar(containerColor=Color.White,tonalElevation=0.dp){listOf("recordings" to "录音","groups" to "组","uploads" to "上传").forEach {(key,label)->NavigationBarItem(selected=tab==key&&selected==null,onClick={tab=key;selected=null},icon={NavGlyph(key)},label={Text(label)})}}},
        snackbarHost={SnackbarHost(snack)}) {padding -> Box(Modifier.padding(padding)) {
        val entry=entries.find {it.id==selected}
        when {
            showCapture&&capture.id!=null -> CaptureScreen(capture,repo)
            entry?.status=="review" -> ReviewScreen(entry,repo,audio,tasks){selected=it}
            entry!=null -> RecordingDetail(entry,repo,audio,tasks){selected=null}
            tab=="groups" -> SpaceConnectionCard(incomingUri,tasks,onInvitationConsumed,entries,repo)
            tab=="uploads" -> UploadHistoryScreen(entries,repo,tasks)
            else -> LocalRecordingsScreen(entries,repo,tasks,onOpen={selected=it},onRecord={
                val draft=entries.firstOrNull {it.isDraft}
                if(capture.id!=null)showCapture=true else if(draft!=null)selected=draft.id else recordingOptions=true
            },active=capture.id!=null)
        }
    }}
    if(recordingOptions)ModalBottomSheet(onDismissRequest={recordingOptions=false}){Column(Modifier.padding(horizontal=24.dp),verticalArrangement=Arrangement.spacedBy(18.dp)){
        Text("开始录音",style=MaterialTheme.typography.headlineSmall)
        Text("默认保存在手机，结束后再决定是否上传。",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick={start(null)},modifier=Modifier.fillMaxWidth().height(52.dp)){Text("仅在手机录音")}
        OutlinedButton(onClick={recordingOptions=false;liveDestination=true},modifier=Modifier.fillMaxWidth().height(52.dp)){Text("选择组，边录边传")}
        Spacer(Modifier.height(24.dp))
    }}
    if(liveDestination)GroupSelectionSheet(title="这次录音传到哪个组？",description="录音过程中持续上传，手机原始音频保留。",confirmText="开始录音并上传到",onDismiss={liveDestination=false},onSelected={start(it)})
}

@Composable private fun LocalRecordingsScreen(entries: List<Entry>,repo: Repository,tasks: UiTasks,onOpen:(String)->Unit,onRecord:()->Unit,active:Boolean) {
    val context=LocalContext.current
    var query by remember {mutableStateOf("")};var selecting by remember {mutableStateOf(false)};var selected by remember {mutableStateOf(setOf<String>())};var uploadSheet by remember {mutableStateOf(false)};var busy by remember {mutableStateOf(false)}
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)tasks.run{val id=withContext(Dispatchers.IO){importAudio(context,repo,uri)};onOpen(id)}}
    val local=entries.filter {it.sourceRecordingId==null&&!it.localAudioRemoved&&it.title.contains(query,true)}
    val chosen=entries.filter {it.id in selected&&it.canUpload}
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal=24.dp).padding(top=28.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){Heading("我的录音");TextButton(onClick={selecting=!selecting;selected=emptySet()}){Text(if(selecting)"取消" else "选择")}}
            Text("保存在这部手机",color=MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(query,{query=it},placeholder={Text("搜索录音…")},singleLine=true,modifier=Modifier.fillMaxWidth())
            if(active)TextButton(onClick=onRecord){Text("● 正在录音 · 返回录音")}
        }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=24.dp)) {
            if(local.isEmpty())item{Column(Modifier.fillMaxWidth().padding(vertical=48.dp),horizontalAlignment=Alignment.CenterHorizontally){Text(if(query.isBlank())"还没有录音" else "没有找到录音",style=MaterialTheme.typography.titleMedium);Text("可以开始录音，或导入已有音频。",color=MaterialTheme.colorScheme.onSurfaceVariant)}}
            items(local,key={it.id}){e->
                Row(Modifier.fillMaxWidth().clickable {if(selecting) {if(e.canUpload)selected=if(e.id in selected)selected-e.id else selected+e.id} else onOpen(e.id)}.padding(vertical=18.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                    if(selecting)Checkbox(e.id in selected,onCheckedChange={selected=if(it)selected+e.id else selected-e.id},enabled=e.canUpload)else Surface(shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.primaryContainer,modifier=Modifier.size(40.dp)){Box(contentAlignment=Alignment.Center){Text("▶",color=MaterialTheme.colorScheme.primary)}}
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){Text(e.title,style=MaterialTheme.typography.titleMedium,maxLines=2);Text("${formatTime(e.durationMs)} · ${e.createdAt.take(10)}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);Text(if(e.isLocalOnly)"仅本地" else if(e.isDraft)"待保存" else if(e.deletePending)"等待撤回" else if(e.audioVerified)"已上传" else "等待上传",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)}
                    TextButton(onClick={onOpen(e.id)}){Text("详情")}
                };HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
            }
        }
        Column(Modifier.padding(horizontal=24.dp,vertical=14.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(selecting)Button(onClick={uploadSheet=true},enabled=chosen.isNotEmpty()&&!busy,modifier=Modifier.fillMaxWidth().height(52.dp)){Text("上传所选（${chosen.size}）")}
            else {Button(onClick=onRecord,modifier=Modifier.fillMaxWidth().height(52.dp)){Text(if(active) "返回录音" else "开始录音")};TextButton(onClick={importer.launch(arrayOf("audio/*"))}){Text("导入音频")}}
        }
    }
    if(uploadSheet)GroupSelectionSheet(description="已选择 ${chosen.size} 条录音",onDismiss={uploadSheet=false},onSelected={target->
        val ids=chosen.map {it.id};uploadSheet=false;busy=true
        tasks.run{try{withContext(Dispatchers.IO){ids.forEach {val deliveryId=requestDelivery(context,repo,it,target);SyncWorker.enqueue(context,deliveryId,true)}};selected=emptySet();selecting=false;tasks.message("已加入上传队列，可在「上传」页面查看。")}finally{busy=false}}
    })
}

@Composable private fun CaptureScreen(capture: CaptureState,repo: Repository) {
    val context=LocalContext.current;val entry=capture.id?.let(repo::get)
    Column(Modifier.fillMaxSize().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.SpaceBetween) {
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(20.dp)) {
            Text(if(capture.paused)"已暂停" else "正在录音",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.SemiBold)
            if(entry?.liveUpload==true)Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=RoundedCornerShape(12.dp)){Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){Text("正在上传到",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant);Text(entry.destinationName.orEmpty(),style=MaterialTheme.typography.titleMedium)}}
            else Text("仅在手机保存",color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(32.dp)) {
            Text(formatTime(capture.elapsedMs),style=MaterialTheme.typography.displayLarge,fontWeight=FontWeight.Light)
            AudioLevelMeter(capture.level,capture.paused)
            if(entry?.liveUpload==true)Text(if(entry.error!=null)"等待连接，音频保留在手机" else "音频持续上传中",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.primary)
        }
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(18.dp)) {
            if(entry?.liveUpload==true)Text("约每 10 秒上传一次。断网时继续本地保存，恢复后补传。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement=Arrangement.spacedBy(14.dp)){OutlinedButton(onClick={RecordingService.action(context,RecordingService.PAUSE)},enabled=!capture.stopping,modifier=Modifier.weight(1f).height(52.dp)){Text(if(capture.paused)"继续" else "暂停")};Button(onClick={RecordingService.action(context,RecordingService.STOP)},enabled=!capture.stopping,modifier=Modifier.weight(1f).height(52.dp),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFBC3E4B))){Text(if(capture.stopping)"正在保存…" else "结束录音")}}
            Text("原始音频保留在手机",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable private fun ReviewScreen(entry: Entry,repo: Repository,audio: AudioPlayer,tasks: UiTasks,onSaved:(String)->Unit) {
    var title by remember(entry.id){mutableStateOf(entry.title)};var discard by remember {mutableStateOf(false)}
    Page {Heading("保存录音");entry.error?.let {Notice(it)};OutlinedTextField(title,{title=it.take(300)},label={Text("录音名称")},modifier=Modifier.fillMaxWidth());Text(formatTime(entry.durationMs),color=MaterialTheme.colorScheme.onSurfaceVariant);AudioControls(entry,audio,tasks);Text("保存后可在录音列表中选择上传。",color=MaterialTheme.colorScheme.onSurfaceVariant);Button(onClick={tasks.run{audio.stop();withContext(Dispatchers.IO){repo.saveDraft(entry.id,title,false)};onSaved(entry.id)}},enabled=entry.parts.isNotEmpty(),modifier=Modifier.fillMaxWidth().height(50.dp)){Text("保存在手机")};TextButton(onClick={discard=true}){Text("放弃这段录音",color=MaterialTheme.colorScheme.error)}}
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("放弃这段录音？")},text={Text("手机上尚未保存的音频将被删除。")},confirmButton={TextButton(onClick={tasks.run{audio.stop();withContext(Dispatchers.IO){repo.remove(entry.id)};discard=false;onSaved("")}}){Text("放弃")}},dismissButton={TextButton(onClick={discard=false}){Text("保留")}})
}
fun statusLabel(status:String):String=when(status){"draft","recording","paused","review"->"待保存";"local_only"->"仅本地";"waiting_upload","uploading"->"上传中";"received","queued","ready"->"已上传";"deleted"->"已撤回";"failed"->"上传失败";else->status}
