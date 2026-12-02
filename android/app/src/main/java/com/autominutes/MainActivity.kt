@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,androidx.compose.foundation.ExperimentalFoundationApi::class)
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
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
@Composable fun Heading(text: String){Text(text,fontSize=30.sp,lineHeight=36.sp,fontWeight=FontWeight.SemiBold, style = MaterialTheme.typography.headlineMedium.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading))}
@Composable fun Notice(text: String){Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=RoundedCornerShape(8.dp)){Text(text,Modifier.padding(14.dp),style=MaterialTheme.typography.bodyMedium)}}
@Composable fun MultipleSpeakers(checked: Boolean,changed:(Boolean)->Unit){Row(verticalAlignment=Alignment.CenterVertically){Checkbox(checked,changed);Text("多人录音")}}

@Composable fun AutoMinutes(incomingUri: String?,onInvitationConsumed:()->Unit) {
    val context=LocalContext.current;val repo=remember {Repository.get(context)}
    val entries by repo.entries.collectAsStateWithLifecycle();val capture by RecordingService.state.collectAsStateWithLifecycle()
    var groupDetail by remember {mutableStateOf(false)}
    var tab by rememberSaveable {mutableStateOf("recordings")};var selected by remember {mutableStateOf<String?>(null)}
    var showCapture by remember {mutableStateOf(false)};var syncTarget by remember {mutableStateOf<Pairing?>(null)};var liveDestination by remember {mutableStateOf(false)}
    var pendingTarget by remember {mutableStateOf<Pairing?>(null)};var pendingLive by remember {mutableStateOf(false)}
    val screenStates=rememberSaveableStateHolder()
    val snack=remember {SnackbarHostState()};val scope=rememberCoroutineScope();val tasks=remember {UiTasks(scope,snack)}
    val audio=remember {AudioPlayer(context).also {it.onError=tasks::message}}
    DisposableEffect(Unit){onDispose {audio.stop()}}
    LaunchedEffect(Unit){RecordingService.recover(context);entries.filterNot {it.isDraft||it.isLocalOnly||it.audioVerified}.forEach {SyncWorker.enqueue(context,it.id)}}
    LaunchedEffect(incomingUri){if(incomingUri!=null){tab="groups";selected=null;showCapture=false}}
    LaunchedEffect(selected,tab,showCapture){audio.stop()}
    LaunchedEffect(capture.id){if(capture.id!=null)syncTarget=null}
    LaunchedEffect(capture.id,capture.stopping){if(showCapture&&capture.id==null){entries.firstOrNull {it.status=="review"}?.let {selected=it.id};showCapture=false}}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){result ->
        if(result[Manifest.permission.RECORD_AUDIO]==true||ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED){RecordingService.start(context,pendingLive,pendingTarget);showCapture=true}else tasks.message("请允许麦克风权限后开始录音。")
    }
    fun start(target: Pairing?){
        if(target!=null&&GroupMemberships(context).all().none {it.token==target.token&&it.memberStatus=="joined"}){syncTarget=null;tasks.message("目标组已不可用，请重新选择。");return}
        pendingTarget=target;pendingLive=target!=null;liveDestination=false;selected=null
        val wanted=buildList {add(Manifest.permission.RECORD_AUDIO);if(Build.VERSION.SDK_INT>=33)add(Manifest.permission.POST_NOTIFICATIONS)}
        if(wanted.any {ContextCompat.checkSelfPermission(context,it)!=PackageManager.PERMISSION_GRANTED})permission.launch(wanted.toTypedArray())
        else {RecordingService.start(context,pendingLive,pendingTarget);showCapture=true}
    }
    BackHandler(enabled=selected!=null||showCapture){selected=null;showCapture=false}
    Scaffold(containerColor=MaterialTheme.colorScheme.background,
        topBar={if(selected!=null||showCapture)Box(Modifier.statusBarsPadding()){DetailBar("录音",onBack={selected=null;showCapture=false})}},
        bottomBar={if(!showCapture&&selected==null&&!(tab=="groups"&&groupDetail))NavigationBar(containerColor=Color.White,tonalElevation=0.dp){listOf("recordings" to "录音","groups" to "组").forEach {(key,label)->NavigationBarItem(selected=tab==key&&selected==null,onClick={tab=key;selected=null},icon={NavGlyph(key)},label={Text(label)})}}},
        snackbarHost={SnackbarHost(snack, Modifier.padding(bottom = if (tab == "groups" && groupDetail) 96.dp else 0.dp))}) {padding -> Box(Modifier.padding(padding)) {
        val entry=entries.find {it.id==selected}
        screenStates.SaveableStateProvider("$tab/${selected ?: "list"}"){when {
            showCapture&&capture.id!=null -> CaptureScreen(capture,repo)
            entry?.status=="review" -> ReviewScreen(entry,repo,audio,tasks){selected=it}
            entry!=null -> RecordingDetail(entry,repo,audio,tasks){selected=null}
            tab=="groups" -> SpaceConnectionCard(incomingUri,tasks,onInvitationConsumed,entries,repo,onPrepareRecording={syncTarget=it;tab="recordings"},onDetailVisible={groupDetail=it})
            else -> LocalRecordingsScreen(entries,repo,tasks,onOpen={selected=it},onRecord={
                val draft=entries.firstOrNull {it.isDraft}
                if(capture.id!=null)showCapture=true else if(draft!=null)selected=draft.id else start(syncTarget)
            },active=capture.id!=null,syncTarget=syncTarget,onSyncTarget={liveDestination=true})
        }}
    }}
    if(liveDestination)SyncDestinationSheet(syncTarget,onDismiss={liveDestination=false},onSelected={syncTarget=it;liveDestination=false})
}

@Composable private fun LocalRecordingsScreen(entries: List<Entry>,repo: Repository,tasks: UiTasks,onOpen:(String)->Unit,onRecord:()->Unit,active:Boolean,syncTarget:Pairing?,onSyncTarget:()->Unit) {
    val context=LocalContext.current
    var query by remember {mutableStateOf("")};var selecting by remember {mutableStateOf(false)};var selected by remember {mutableStateOf(setOf<String>())};var uploadSheet by remember {mutableStateOf(false)};var busy by remember {mutableStateOf(false)}
    var menu by remember {mutableStateOf(false)};var searching by remember {mutableStateOf(false)}
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)tasks.run{val id=withContext(Dispatchers.IO){importAudio(context,repo,uri)};onOpen(id)}}
    val local=entries.filter {it.sourceRecordingId==null&&!it.localAudioRemoved&&it.title.contains(query,true)}
    val chosen=entries.filter {it.id in selected&&it.canUpload}
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal=24.dp).padding(top=8.dp,bottom=8.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min=AppLayout.headerHeight),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){Heading("录音");if(selecting)TextButton(onClick={selecting=false;selected=emptySet()}){Text("取消")}else Box{IconButton(modifier=Modifier.size(AppLayout.actionSlot),onClick={menu=true}){ActionGlyph("more","录音菜单")};DropdownMenu(expanded=menu,onDismissRequest={menu=false}){DropdownMenuItem(text={Text("选择音频")},onClick={menu=false;selecting=true});DropdownMenuItem(text={Text("导入音频")},onClick={menu=false;importer.launch(arrayOf("audio/*"))});DropdownMenuItem(text={Text("搜索录音")},onClick={menu=false;searching=!searching;query=""})}}}
            if(searching)OutlinedTextField(query,{query=it},placeholder={Text("搜索录音…")},singleLine=true,modifier=Modifier.fillMaxWidth())
            if(active)TextButton(onClick=onRecord){Text("● 正在录音 · 返回录音")}
        }
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=24.dp)) {
            if(local.isEmpty())item{Column(Modifier.fillMaxWidth().padding(vertical=48.dp),horizontalAlignment=Alignment.CenterHorizontally){Text(if(query.isBlank())"还没有录音" else "没有找到录音",style=MaterialTheme.typography.titleMedium);Text("可以开始录音，或导入已有音频。",color=MaterialTheme.colorScheme.onSurfaceVariant)}}
            items(local,key={it.id}){e->
                Row(Modifier.fillMaxWidth().combinedClickable(onLongClick={if(e.canUpload){selecting=true;selected=selected+e.id}},onClick={if(selecting) {if(e.canUpload)selected=if(e.id in selected)selected-e.id else selected+e.id} else onOpen(e.id)}).heightIn(min=72.dp).padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(AppLayout.listGap)) {
                    if(selecting)Checkbox(e.id in selected,onCheckedChange={selected=if(it)selected+e.id else selected-e.id},enabled=e.canUpload)else Surface(shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.primaryContainer,modifier=Modifier.size(40.dp)){Box(contentAlignment=Alignment.Center){ActionGlyph("wave")}}
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){Text(e.title,style=MaterialTheme.typography.titleMedium,maxLines=2);Text("${formatTime(e.durationMs)} · ${e.createdAt.take(10)}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);if(e.isDraft||e.deletePending||(e.error!=null&&!e.audioVerified&&!e.isLocalOnly))Text(if(e.isDraft)"待保存" else if(e.deletePending)"等待撤回" else "上传待重试",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)}
                    if(!selecting)Box(Modifier.size(AppLayout.actionSlot),contentAlignment=Alignment.Center){ActionGlyph("next")}
                };HorizontalDivider(Modifier.padding(start = AppLayout.leadingSlot + AppLayout.listGap, end = AppLayout.actionSlot / 2), color=MaterialTheme.colorScheme.outlineVariant)
            }
        }
        HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
        Column(Modifier.padding(horizontal=24.dp,vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
            if(selecting)Button(onClick={uploadSheet=true},enabled=chosen.isNotEmpty()&&!busy,shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth().heightIn(min=AppLayout.actionSlot)){Text("上传所选（${chosen.size}）")}
            else {if(!active)Row(Modifier.fillMaxWidth().clickable(onClick=onSyncTarget).heightIn(min=AppLayout.actionSlot).padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){Text(if(syncTarget==null)"同步上传" else "同步上传到",modifier=Modifier.weight(1f));Text(syncTarget?.groupTitle()?:"关闭",modifier=Modifier.widthIn(max=160.dp),maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,color=if(syncTarget==null)MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary);Spacer(Modifier.width(8.dp));ActionGlyph("next")};Button(onClick=onRecord,shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth().heightIn(min=AppLayout.actionSlot)){Text(if(active) "返回录音" else "开始录音")}}
        }
    }
    if(uploadSheet)GroupSelectionSheet(description="已选择 ${chosen.size} 条录音",onDismiss={uploadSheet=false},onSelected={target->
        val ids=chosen.map {it.id};uploadSheet=false;busy=true
        tasks.run{try{withContext(Dispatchers.IO){ids.forEach {val deliveryId=requestDelivery(context,repo,it,target);SyncWorker.enqueue(context,deliveryId,true)}};selected=emptySet();selecting=false;tasks.message("已加入上传队列，可在目标组中查看。")}finally{busy=false}}
    })
}

@Composable private fun CaptureScreen(capture: CaptureState,repo: Repository) {
    val context=LocalContext.current;val entry=capture.id?.let(repo::get)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(32.dp)) {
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
            Row(horizontalArrangement=Arrangement.spacedBy(14.dp)){OutlinedButton(onClick={RecordingService.action(context,RecordingService.PAUSE)},enabled=!capture.stopping,modifier=Modifier.weight(1f).heightIn(min=AppLayout.actionSlot)){Text(if(capture.paused)"继续" else "暂停")};Button(onClick={RecordingService.action(context,RecordingService.STOP)},enabled=!capture.stopping,modifier=Modifier.weight(1f).heightIn(min=AppLayout.actionSlot),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFBC3E4B))){Text(if(capture.stopping)"正在保存…" else "结束录音")}}
            Text("原始音频保留在手机",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable private fun ReviewScreen(entry: Entry,repo: Repository,audio: AudioPlayer,tasks: UiTasks,onSaved:(String)->Unit) {
    var title by remember(entry.id){mutableStateOf(entry.title)};var discard by remember {mutableStateOf(false)}
    Page {Heading("保存录音");entry.error?.let {Notice(it)};OutlinedTextField(title,{title=it.take(300)},label={Text("录音名称")},modifier=Modifier.fillMaxWidth());Text(formatTime(entry.durationMs),color=MaterialTheme.colorScheme.onSurfaceVariant);AudioControls(entry,audio,tasks);Text("保存后可在录音列表中选择上传。",color=MaterialTheme.colorScheme.onSurfaceVariant);Button(onClick={tasks.run{audio.stop();withContext(Dispatchers.IO){repo.saveDraft(entry.id,title,false)};onSaved(entry.id)}},enabled=entry.parts.isNotEmpty(),modifier=Modifier.fillMaxWidth().heightIn(min=AppLayout.actionSlot)){Text("保存在手机")};TextButton(onClick={discard=true}){Text("放弃这段录音",color=MaterialTheme.colorScheme.error)}}
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("放弃这段录音？")},text={Text("手机上尚未保存的音频将被删除。")},confirmButton={TextButton(onClick={tasks.run{audio.stop();withContext(Dispatchers.IO){repo.remove(entry.id)};discard=false;onSaved("")}}){Text("放弃")}},dismissButton={TextButton(onClick={discard=false}){Text("保留")}})
}
fun statusLabel(status:String):String=when(status){"draft","recording","paused","review"->"待保存";"local_only"->"仅本地";"waiting_upload","uploading"->"上传中";"received","queued","ready"->"已上传";"deleted"->"已撤回";"failed"->"上传失败";else->status}
