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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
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
                primaryContainer=Color(0xFFE4EBFF),secondaryContainer=Color(0xFFE4EBFF)),shapes=Shapes(small=RoundedCornerShape(8.dp),medium=RoundedCornerShape(12.dp),large=RoundedCornerShape(20.dp))) {AutoMinutes(uri){incoming.value=null;intent.data=null}}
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
    var localTranscript by remember { mutableStateOf<RecordingTranscriptTarget?>(null) }
    var groupDetail by remember {mutableStateOf(false)}
    var tab by rememberSaveable {mutableStateOf("recordings")};var selected by rememberSaveable {mutableStateOf<String?>(null)}
    var showCapture by rememberSaveable {mutableStateOf(false)};var syncTarget by remember {mutableStateOf<Pairing?>(null)};var liveDestination by remember {mutableStateOf(false)}
    var lastCaptureId by remember { mutableStateOf<String?>(null) }
    var liveTranscript by remember { mutableStateOf(false) }
    var pendingTranscript by remember { mutableStateOf(false) }
    var pendingTarget by remember {mutableStateOf<Pairing?>(null)};var pendingLive by remember {mutableStateOf(false)}
    val screenStates=rememberSaveableStateHolder()
    val snack=remember {SnackbarHostState()};val scope=rememberCoroutineScope();val tasks=remember {UiTasks(scope,snack)}
    val audio=remember {AudioPlayer(context).also {it.onError=tasks::message}}
    DisposableEffect(Unit){onDispose {audio.stop()}}
    LaunchedEffect(Unit){withContext(Dispatchers.IO){entries.filter {it.deletePending}.forEach {e->
        val t=PairingStore(context,"withdraw-${e.remoteId}.enc").load() ?: PairingStore(context,"destination-${e.id}.enc").load()
        if(t!=null) queueWithdrawal(context,t,e.remoteId,e.id) else repo.update(e.id){it.copy(deletePending=false)}
    }}}
    LaunchedEffect(Unit){RecordingService.recover(context);entries.filterNot {it.isDraft||it.isLocalOnly||it.audioVerified}.forEach {SyncWorker.enqueue(context,it.id)}}
    LaunchedEffect(incomingUri){if(incomingUri!=null){tab="groups";selected=null;localTranscript=null;showCapture=false}}
    LaunchedEffect(selected,tab,showCapture,localTranscript){audio.stop()}
    LaunchedEffect(capture.id){if(capture.id!=null){lastCaptureId=capture.id;syncTarget=null;liveTranscript=false}}
    LaunchedEffect(capture.id,capture.stopping){if(showCapture&&capture.id==null){selected=lastCaptureId ?: entries.firstOrNull {it.status=="review"}?.id;showCapture=false}}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){result ->
        if(result[Manifest.permission.RECORD_AUDIO]==true||ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED){RecordingService.start(context,pendingLive,pendingTarget,pendingTranscript);showCapture=true}else tasks.message("请允许麦克风权限后开始录音。")
    }
    fun start(target: Pairing?){
        if(target!=null && PairingStore(context,"personal-source.enc").load()==null) PairingStore(context,"personal-source.enc").save(target)
        if(target!=null&&GroupMemberships(context).all().none {it.token==target.token&&it.memberStatus=="joined"}){syncTarget=null;tasks.message("目标组已不可用，请重新选择。");return}
        pendingTarget=target;pendingLive=target!=null;pendingTranscript=target!=null&&liveTranscript;liveDestination=false;selected=null
        val wanted=buildList {add(Manifest.permission.RECORD_AUDIO);if(Build.VERSION.SDK_INT>=33)add(Manifest.permission.POST_NOTIFICATIONS)}
        if(wanted.any {ContextCompat.checkSelfPermission(context,it)!=PackageManager.PERMISSION_GRANTED})permission.launch(wanted.toTypedArray())
        else {RecordingService.start(context,pendingLive,pendingTarget,pendingTranscript);showCapture=true}
    }
    BackHandler(enabled=selected!=null||showCapture){
        if (localTranscript != null) localTranscript = null
        else {selected=null;showCapture=false}
    }
    Scaffold(containerColor=Color.White,
        topBar={if((selected!=null||showCapture)&&localTranscript==null)Box(Modifier.statusBarsPadding()){DetailBar(if(showCapture) (if(capture.paused)"已暂停" else "正在录音") else "",onBack={selected=null;showCapture=false}){
            if(showCapture) StatusChip(if(capture.paused)"已暂停" else "录音中",if(capture.paused)ChipTone.Wait else ChipTone.Live,modifier=Modifier.padding(end=4.dp))
        }}},
        bottomBar={if(!showCapture&&selected==null&&!(tab=="groups"&&groupDetail))Column{HorizontalDivider(color=Am.line);NavigationBar(containerColor=Color.White,tonalElevation=0.dp){listOf("recordings" to "录音","groups" to "组").forEach {(key,label)->
            val on=tab==key&&selected==null
            NavigationBarItem(selected=on,onClick={tab=key;selected=null},icon={Glyph(if(key=="groups")"folder" else "dot",if(on)Am.blueInk else Am.muted,22.dp)},
                label={Text(label,fontWeight=if(on)FontWeight.SemiBold else FontWeight.Normal)},
                colors=NavigationBarItemDefaults.colors(indicatorColor=Am.blueSoft,selectedTextColor=Am.blueInk,unselectedTextColor=Am.muted))}}}},
        snackbarHost={SnackbarHost(snack, Modifier.padding(bottom = if (tab == "groups" && groupDetail) 96.dp else 0.dp))}) {padding -> Box(Modifier.padding(padding)) {
        val entry=entries.find {it.id==selected}
        screenStates.SaveableStateProvider("$tab/${selected ?: "list"}"){when {
            showCapture&&capture.id!=null -> CaptureScreen(capture,repo)
            entry?.status=="review" -> ReviewScreen(entry,repo,audio,tasks){selected=it}
            entry!=null && localTranscript!=null -> {
                val target = requireNotNull(localTranscript)
                CaptureTranscriptScreen(target.group,target.captureId,tasks,title=entry.title,local=entry){localTranscript=null}
            }
            entry!=null -> RecordingDetail(entry,entries,repo,audio,tasks,onTranscript={localTranscript=it}){selected=null}
            tab=="groups" -> SpaceConnectionCard(incomingUri,tasks,onInvitationConsumed,entries,repo,onPrepareRecording={syncTarget=it;liveTranscript=false;tab="recordings"},onDetailVisible={groupDetail=it})
            else -> LocalRecordingsScreen(entries,repo,tasks,onOpen={selected=it},onRecord={
                val draft=entries.firstOrNull {it.isDraft}
                if(capture.id!=null)showCapture=true else if(draft!=null)selected=draft.id else start(syncTarget)
            },active=capture.id!=null,syncTarget=syncTarget,onSyncTarget={liveDestination=true},
                liveTranscript=liveTranscript,onLiveTranscript={liveTranscript=it})
        }}
    }}
    if(liveDestination)DestinationSheet(syncTarget,liveTranscript,onDismiss={liveDestination=false},onDone={target,live->syncTarget=target;liveTranscript=target!=null&&live;liveDestination=false})
}

@Composable private fun LocalRecordingsScreen(entries: List<Entry>,repo: Repository,tasks: UiTasks,onOpen:(String)->Unit,onRecord:()->Unit,active:Boolean,syncTarget:Pairing?,onSyncTarget:()->Unit,liveTranscript:Boolean,onLiveTranscript:(Boolean)->Unit) {
    val context=LocalContext.current
    var query by remember {mutableStateOf("")};var selecting by remember {mutableStateOf(false)};var selected by remember {mutableStateOf(setOf<String>())};var uploadSheet by remember {mutableStateOf(false)};var busy by remember {mutableStateOf(false)}
    var menu by remember {mutableStateOf(false)};var searching by remember {mutableStateOf(false)}
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)tasks.run{val id=withContext(Dispatchers.IO){importAudio(context,repo,uri)};onOpen(id)}}
    val local=entries.filter {it.sourceRecordingId==null&&!it.localAudioRemoved&&it.title.contains(query,true)}.sortedByDescending {it.createdAt}
    val chosen=entries.filter {it.id in selected&&it.canUpload}
    fun deliveriesOf(e: Entry)=entries.filter {(it.id==e.id||it.sourceRecordingId==e.id)&&it.destinationId!=null&&it.destinationId!="direct"&&
        it.destinationId?.startsWith("personal:")!=true&&!it.isLocalOnly&&it.uploadRequested}
    Column(Modifier.fillMaxSize()) {
        PageTitle(if(selecting)"已选 ${chosen.size} 条" else "录音") {
            if(selecting) TextButton(onClick={selecting=false;selected=emptySet()}){Text("取消",fontSize=15.sp)}
            else {
                IconButton(modifier=Modifier.size(AppLayout.actionSlot),onClick={searching=!searching;query=""}){Glyph("search",Am.ink,22.dp,"搜索录音")}
                Box{IconButton(modifier=Modifier.size(AppLayout.actionSlot),onClick={menu=true}){Glyph("more",Am.ink,22.dp,"录音菜单")}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        DropdownMenuItem(text={Text("选择多条上传")},onClick={menu=false;selecting=true})
                        DropdownMenuItem(text={Text("导入音频文件")},onClick={menu=false;importer.launch(arrayOf("*/*"))})
                    }}
            }
        }
        if(searching)OutlinedTextField(query,{query=it},placeholder={Text("搜索录音名称…")},singleLine=true,shape=RoundedCornerShape(10.dp),
            leadingIcon={Glyph("search",Am.muted,18.dp)},modifier=Modifier.fillMaxWidth().padding(horizontal=Am.gutter).padding(bottom=8.dp))
        LazyColumn(Modifier.weight(1f)) {
            if(local.isEmpty())item{Column(Modifier.fillMaxWidth().padding(vertical=56.dp,horizontal=Am.gutter),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)){
                Text(if(query.isBlank())"还没有录音" else "没有找到录音",fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
                Text(if(query.isBlank())"点下方「开始录音」，或从右上角菜单导入音频。" else "换个关键词试试。",fontSize=13.sp,color=Am.muted)}}
            local.groupBy {dayLabel(it.createdAt)}.forEach {(day,rows)->
                item(key="day-$day"){SectionLabel(day)}
                items(rows,key={it.id}){e->
                    val (chip,tone)=e.uploadChip(deliveriesOf(e))
                    val isSel=e.id in selected
                    Row(Modifier.fillMaxWidth().background(if(isSel)Am.blueWash else Color.White)
                        .combinedClickable(onLongClick={if(e.canUpload){selecting=true;selected=selected+e.id}},onClick={if(selecting) {if(e.canUpload)selected=if(isSel)selected-e.id else selected+e.id} else onOpen(e.id)})
                        .heightIn(min=64.dp).padding(horizontal=Am.gutter,vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        if(selecting)Checkbox(isSel,onCheckedChange=null,enabled=e.canUpload,modifier=Modifier.size(24.dp))
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                            Text(displayTitle(e.title),fontSize=15.sp,lineHeight=22.sp,fontWeight=FontWeight.SemiBold,color=Am.ink,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text(if(isAutoTitle(e.title)) formatTime(e.durationMs) else "${clockTime(e.createdAt)} · ${formatTime(e.durationMs)}",fontSize=12.sp,color=Am.muted,fontWeight=FontWeight.Normal,style=MaterialTheme.typography.bodySmall.copy(fontFeatureSettings="tnum"))
                        }
                        StatusChip(chip,tone)
                    }
                    HorizontalDivider(Modifier.padding(start=Am.gutter),color=Am.line)
                }
            }
        }
        Dock {
            if(selecting) PrimaryButton(if(chosen.isEmpty())"选择要上传的录音" else "上传所选（${chosen.size}）",onClick={uploadSheet=true},enabled=chosen.isNotEmpty()&&!busy)
            else if(active) PrimaryButton("返回正在进行的录音",onClick=onRecord,color=Am.danger)
            else {
                Row(Modifier.fillMaxWidth().heightIn(min=44.dp).clip(RoundedCornerShape(10.dp)).background(Am.panel).clickable(onClickLabel="选择录音去向",onClick=onSyncTarget).padding(horizontal=12.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Text("去向",fontSize=13.sp,color=Am.muted)
                    Text(if(syncTarget==null)"仅保存在手机" else "边录边传 · ${syncTarget.groupTitle()}"+if(liveTranscript)" · 实时转写" else "",
                        Modifier.weight(1f),fontSize=13.sp,fontWeight=FontWeight.SemiBold,color=if(syncTarget==null)Am.ink else Am.blueInk,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Glyph("down",Am.muted,16.dp)
                }
                PrimaryButton("开始录音",onClick=onRecord,leading={Box(Modifier.size(10.dp).clip(CircleShape).background(Color.White))})
            }
        }
    }
    if(uploadSheet)GroupSelectionSheet(description="已选择 ${chosen.size} 条录音",onDismiss={uploadSheet=false},onSelected={target->
        val ids=chosen.map {it.id};uploadSheet=false;busy=true
        tasks.run{try{withContext(Dispatchers.IO){ids.forEach {val deliveryId=requestDelivery(context,repo,it,target);SyncWorker.enqueue(context,deliveryId,true)}};selected=emptySet();selecting=false;tasks.message("已加入上传队列，可在目标组中查看。")}finally{busy=false}}
    })
}

@Composable private fun CaptureScreen(capture: CaptureState,repo: Repository) {
    val context=LocalContext.current
    val entry=capture.id?.let(repo::get)
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).padding(horizontal=Am.gutter).padding(top=4.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                val live=entry?.liveUpload==true
                IconTile(if(live)"folder" else "phone",live,28.dp)
                Text(if(live) entry?.destinationName?.split(" / ")?.lastOrNull().orEmpty() else "仅保存在手机",fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=Am.ink,
                    maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,modifier=Modifier.weight(1f,fill=false))
                if(live) Text(if(entry?.error!=null)"· 网络中断，录音继续" else "· 音频上传中",fontSize=13.sp,color=if(entry?.error!=null)Am.warn else Am.muted,maxLines=1)
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                Text(formatTime(capture.elapsedMs),fontSize=52.sp,lineHeight=56.sp,fontWeight=FontWeight.Light,color=if(capture.paused)Am.muted else Am.ink,
                    style=MaterialTheme.typography.displayMedium.copy(fontFeatureSettings="tnum"))
                Box(Modifier.weight(1f)){AudioLevelMeter(capture.level,capture.paused,compact=true)}
            }
            if(entry?.liveTranscript==true) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("实时稿",Modifier.weight(1f),fontSize=14.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
                    Text("仅本机显示 · 结束后生成正式稿",fontSize=12.sp,color=Am.muted)
                }
                Box(Modifier.weight(1f).padding(bottom=8.dp)) { LiveTranscriptPanel(entry) }
            } else Spacer(Modifier.weight(1f))
        }
        Dock(divider=false) {
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                SecondaryButton(if(capture.paused)"继续" else "暂停",onClick={RecordingService.action(context,RecordingService.PAUSE)},enabled=!capture.stopping,
                    modifier=Modifier.weight(1f),leading={Glyph(if(capture.paused)"play" else "pause",Am.ink,16.dp)})
                PrimaryButton(if(capture.stopping)"保存中…" else "结束",onClick={RecordingService.action(context,RecordingService.STOP)},enabled=!capture.stopping,
                    modifier=Modifier.weight(1f),color=Am.danger,leading={Glyph("stop",Color.White,14.dp)})
            }
        }
    }
}

@Composable private fun ReviewScreen(entry: Entry,repo: Repository,audio: AudioPlayer,tasks: UiTasks,onSaved:(String)->Unit) {
    var title by remember(entry.id){mutableStateOf(entry.title)};var discard by remember {mutableStateOf(false)}
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=Am.gutter),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Text("保存录音",fontSize=24.sp,lineHeight=30.sp,fontWeight=FontWeight.Bold,color=Am.ink)
            entry.error?.takeIf {!entry.liveUpload}?.let {Notice(it)}
            OutlinedTextField(title,{title=it.take(300)},label={Text("名称")},singleLine=true,shape=RoundedCornerShape(10.dp),modifier=Modifier.fillMaxWidth())
            PlayerBar(entry,audio,tasks)
            if(entry.liveUpload) Row(Modifier.fillMaxWidth().border(1.dp,Am.line,RoundedCornerShape(12.dp)).padding(14.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                IconTile("folder")
                Column(Modifier.weight(1f)) {
                    Text(entry.destinationName?.split(" / ")?.lastOrNull().orEmpty(),fontSize=15.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
                    Text(if(entry.error!=null)"网络恢复后继续上传，保存不受影响" else "边录边传的音频会交到这个组",fontSize=12.sp,color=Am.muted)
                }
                if(entry.error!=null) StatusChip("待重试",ChipTone.Wait) else StatusChip("上传中",ChipTone.Blue)
            }
            Text(if(entry.liveUpload)"手机上也会留一份原始音频。" else "录音只保存在这部手机上。之后可以在详情里上传到组。",fontSize=13.sp,color=Am.muted)
        }
        Dock(divider=false) {
            PrimaryButton(if(entry.liveUpload)"保存" else "保存在手机",enabled=entry.parts.isNotEmpty(),onClick={tasks.run{audio.stop();withContext(Dispatchers.IO){repo.saveDraft(entry.id,title,false)};onSaved(entry.id)}})
            TextButton(onClick={discard=true},modifier=Modifier.fillMaxWidth().heightIn(min=44.dp)){Text("放弃这段录音",color=Am.danger,fontSize=15.sp)}
        }
    }
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("放弃这段录音？")},text={Text("手机上尚未保存的音频将被删除。")},confirmButton={TextButton(onClick={tasks.run{audio.stop();withContext(Dispatchers.IO){repo.remove(entry.id)};discard=false;onSaved("")}}){Text("放弃",color=Am.danger)}},dismissButton={TextButton(onClick={discard=false}){Text("保留")}})
}
fun statusLabel(status:String):String=when(status){"draft","recording","paused","review"->"待保存";"local_only"->"仅本地";"waiting_upload","uploading"->"上传中";"received","queued","ready"->"已上传";"deleted"->"已撤回";"failed"->"上传失败";else->status}
