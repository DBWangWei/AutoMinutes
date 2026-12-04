@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.autominutes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun SpaceConnectionCard(incomingUri: String?,tasks: UiTasks,onInvitationConsumed:()->Unit,entries:List<Entry>,repo:Repository,onPrepareRecording:(Pairing)->Unit,onDetailVisible:(Boolean)->Unit) {
    val context=LocalContext.current;val registry=remember {GroupMemberships(context)}
    var groups by remember {mutableStateOf(registry.all())};var statuses by remember {mutableStateOf(mapOf<String,String>())}
    var joining by remember {mutableStateOf(false)};var link by remember {mutableStateOf("")};var busy by remember {mutableStateOf(false)}
    var listMenu by remember {mutableStateOf(false)}
    var connectionDetails by remember {mutableStateOf<String?>(null)}
    var showLeft by remember {mutableStateOf(false)}
    var groupMenu by remember {mutableStateOf(false)}
    var leaving by remember {mutableStateOf(false)}
    var adding by remember {mutableStateOf(false)}
    var picking by remember {mutableStateOf(false)}
    var chosen by remember {mutableStateOf(setOf<String>())}
    val groupsScroll = rememberLazyListState()
    var openedGroup by remember {mutableStateOf<Pairing?>(null)}
    // The picker returns to the group that launched it, even after activity recreation.
    var importingGroupToken by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val audioImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val token = importingGroupToken
        importingGroupToken = null
        if (uri != null && token != null) tasks.run {
            val queued = withContext(Dispatchers.IO) {
                val sourceId = importAudio(context, repo, uri)
                val target = registry.all().firstOrNull { it.token == token && it.memberStatus == "joined" }
                if (target == null) false else {
                    val deliveryId = requestDelivery(context, repo, sourceId, target)
                    SyncWorker.enqueue(context, deliveryId, true)
                    true
                }
            }
            tasks.message(if (queued) "已保存在本机，正在上传到此组。" else "已保存在本机。目标组不可用，可稍后重新选择。")
        }
    }
    DisposableEffect(openedGroup){onDetailVisible(openedGroup!=null);onDispose {onDetailVisible(false)}}
    openedGroup?.let { group ->
        BackHandler { openedGroup = null }
        UploadHistoryScreen(
            entries, repo, tasks, group,
            onAdd = if (group.memberStatus == "joined") ({ adding = true }) else null,
            toolbar = { refresh, refreshing ->
                DetailBar("", onBack = { openedGroup = null }) {
                    Box {
                        IconButton(modifier = Modifier.size(AppLayout.actionSlot), onClick = { groupMenu = true }) { Glyph("more", Am.ink, 22.dp, "组操作") }
                        DropdownMenu(expanded = groupMenu, onDismissRequest = { groupMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("刷新记录") }, enabled = !refreshing,
                                onClick = { groupMenu = false; refresh() }
                            )
                            if (group.memberStatus != "left") DropdownMenuItem(
                                text = { Text("退出组", color = Am.danger) },
                                onClick = { groupMenu = false; leaving = true }
                            )
                        }
                    }
                }
            }
        )
        if(leaving)AlertDialog(onDismissRequest={leaving=false},title={Text("退出${group.groupTitle()}？")},text={Text("已上传内容保留，仍可在已退出的组中查看和撤回。本地录音不会删除。")},confirmButton={TextButton(onClick={tasks.run{check(entries.none {it.destinationId==group.spaceId&&!it.isLocalOnly&&(!it.audioVerified||it.deletePending)}){"请先完成或撤回未完成的上传，再退出组。"};withContext(Dispatchers.IO){Api(group).request("POST","/v1/spaces/membership/leave",org.json.JSONObject())};val target=group.copy(memberStatus="left");registry.update(target);groups=registry.all();openedGroup=null;leaving=false;tasks.message("已退出组")}}){Text("退出组")}},dismissButton={TextButton(onClick={leaving=false}){Text("取消")}})
        if (adding) ModalBottomSheet(
            onDismissRequest = { adding = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = AppLayout.pageInset).padding(bottom = 16.dp)) {
                Text("交录音到这个组", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Am.ink, modifier = Modifier.padding(bottom = 8.dp))
                AddAudioOption("从手机里的录音选择", "已经录好的录音，可以多选") {
                    adding = false
                    picking = true
                    chosen = emptySet()
                }
                HorizontalDivider()
                AddAudioOption("导入音频文件", "用其他应用录的 m4a、mp3、wav 等") {
                    adding = false
                    importingGroupToken = group.token
                    audioImporter.launch(arrayOf("*/*"))
                }
                HorizontalDivider()
                AddAudioOption("现在开始边录边传", "录音时音频会持续交到这个组") {
                    adding = false
                    onPrepareRecording(group)
                }
            }
        }
        if (picking) ModalBottomSheet(
            onDismissRequest = { picking = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = AppLayout.pageInset).padding(bottom = 16.dp)) {
                Text("选择录音", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Am.ink)
                Text(group.groupTitle(), modifier = Modifier.padding(vertical = 8.dp), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val recordings = entries.filter { it.sourceRecordingId == null && !it.localAudioRemoved && it.canUpload }
                LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 360.dp)) {
                    if (recordings.isEmpty()) item {
                        Text("还没有可上传的录音。", Modifier.padding(vertical = 16.dp))
                    }
                    items(recordings, key = { it.id }) { entry ->
                        val checked = entry.id in chosen
                        Row(Modifier.fillMaxWidth()
                            .toggleable(value = checked, role = Role.Checkbox, onValueChange = {
                                chosen = if (it) chosen + entry.id else chosen - entry.id
                            }).heightIn(min = 56.dp).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Checkbox(checked, onCheckedChange = null)
                            Column {
                                Text(displayTitle(entry.title), fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${shortDate(entry.createdAt)} · ${formatTime(entry.durationMs)}", fontSize = 12.sp, color = Am.muted)
                            }
                        }
                    }
                }
                PrimaryButton(
                    if (chosen.isEmpty()) "选择要上传的录音" else "上传 ${chosen.size} 条录音",
                    enabled = chosen.isNotEmpty(),
                    onClick = {
                        val ids = chosen.toList()
                        picking = false
                        tasks.run {
                            withContext(Dispatchers.IO) {
                                ids.forEach {
                                    val id = requestDelivery(context, repo, it, group)
                                    SyncWorker.enqueue(context, id, true)
                                }
                            }
                            tasks.message("已加入上传队列")
                        }
                    },
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
        return
    }
    val scanner=rememberLauncherForActivityResult(ScanContract()){result->result.contents?.let {link=it;joining=true}}
    suspend fun refresh(){
        val updated=groups.map {group->
            try {val value=withContext(Dispatchers.IO){Api(group).request("GET","/v1/spaces/membership")};val target=group.copy(spaceTitle=value.getString("path"),groupName=null,discussionTitle=null,teacherName=value.stringOrNull("teacherName"),memberStatus=value.getString("status"));registry.update(target);statuses=statuses-(group.token);target}
            catch(e:Exception){if(e is kotlinx.coroutines.CancellationException)throw e;statuses=statuses+(group.token to membershipConnectionError(group,e));group}
        };groups=updated
    }
    LaunchedEffect(Unit){refresh()}
    LaunchedEffect(incomingUri){if(incomingUri?.startsWith("autominutes://join")==true){link=incomingUri;joining=true;onInvitationConsumed()}}
    val visibleGroups=groups.filter {if(showLeft)it.memberStatus=="left" else it.memberStatus !in setOf("left","deleted")}
    val troubled=visibleGroups.filter {statuses.containsKey(it.token)}
    Column(Modifier.fillMaxSize()) {
        PageTitle(if(showLeft)"已退出的组" else "组") {
            OutlinedButton(onClick={joining=true},modifier=Modifier.heightIn(min=40.dp),shape=RoundedCornerShape(10.dp),
                border=androidx.compose.foundation.BorderStroke(1.dp,Am.lineStrong),contentPadding=PaddingValues(horizontal=12.dp),
                colors=ButtonDefaults.outlinedButtonColors(contentColor=Am.ink)){Glyph("qr",Am.ink,16.dp);Spacer(Modifier.width(6.dp));Text("加入组",fontSize=14.sp,fontWeight=FontWeight.SemiBold)}
            Box{IconButton(modifier=Modifier.size(AppLayout.actionSlot),onClick={listMenu=true}){Glyph("more",Am.ink,22.dp,"组菜单")};DropdownMenu(expanded=listMenu,onDismissRequest={listMenu=false}){
                DropdownMenuItem(enabled=!busy,text={Text(if(busy)"刷新中…" else "刷新成员状态")},onClick={listMenu=false;tasks.run{busy=true;try{refresh()}finally{busy=false}}})
                if(groups.any {it.memberStatus=="left"})DropdownMenuItem(text={Text(if(showLeft)"返回我的组" else "已退出的组")},onClick={listMenu=false;showLeft=!showLeft})
            }}
        }
        if(troubled.isNotEmpty()) Banner(if(troubled.size==1)"「${troubled[0].groupTitle()}」暂时连不上服务器" else "${troubled.size} 个组暂时连不上服务器","查看原因"){
            connectionDetails=troubled.joinToString("\n\n"){"${it.groupTitle()}\n${statuses[it.token]}"}
        }
        LazyColumn(Modifier.weight(1f), state = groupsScroll) {
            if(visibleGroups.isEmpty())item{Column(Modifier.fillMaxWidth().padding(vertical=56.dp,horizontal=Am.gutter),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)){
                Text(if(showLeft)"没有已退出的组" else "还没有加入组",fontSize=16.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
                Text("扫描老师给的二维码，或粘贴邀请链接。",fontSize=13.sp,color=Am.muted)}}
            items(visibleGroups,key={it.token}){group->
                val offline=statuses.containsKey(group.token)
                Row(Modifier.fillMaxWidth().clickable {openedGroup=group}.heightIn(min=68.dp).padding(horizontal=Am.gutter,vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically){
                    IconTile("folder",!offline&&group.memberStatus=="joined")
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                        Text(group.groupTitle(),fontSize=15.sp,lineHeight=22.sp,fontWeight=FontWeight.SemiBold,color=Am.ink,maxLines=2,overflow=TextOverflow.Ellipsis)
                        val meta=listOfNotNull(group.groupSubtitle(visibleGroups).takeIf(String::isNotBlank),
                            when { offline -> null; group.memberStatus=="closed" -> "已关闭"; group.memberStatus=="left" -> "已退出"; else -> null }).joinToString(" · ")
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            if(offline) Text("● 连不上",fontSize=12.sp,color=Am.warn)
                            if(meta.isNotBlank()) Text(meta,fontSize=12.sp,color=Am.muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                    Glyph("next",Am.faint,18.dp)
                }
                HorizontalDivider(Modifier.padding(start=Am.gutter),color=Am.line)
            }
        }
    }
    connectionDetails?.let {detail->AlertDialog(onDismissRequest={connectionDetails=null},title={Text("连接状态")},text={Text(detail)},confirmButton={TextButton(onClick={connectionDetails=null}){Text("关闭")}})}
    if(joining)ModalBottomSheet(onDismissRequest={joining=false},containerColor=androidx.compose.ui.graphics.Color.White){Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=Am.gutter),verticalArrangement=Arrangement.spacedBy(14.dp)){
        Text("加入组",fontSize=18.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
        PrimaryButton("扫描二维码",onClick={scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("").setBeepEnabled(false).setOrientationLocked(true).setCaptureActivity(ScanActivity::class.java))},enabled=!busy,
            leading={Glyph("qr",androidx.compose.ui.graphics.Color.White,18.dp)})
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){HorizontalDivider(Modifier.weight(1f),color=Am.line);Text("或",fontSize=12.sp,color=Am.muted);HorizontalDivider(Modifier.weight(1f),color=Am.line)}
        OutlinedTextField(link,{link=it},label={Text("粘贴邀请链接")},maxLines=3,shape=RoundedCornerShape(10.dp),visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        SecondaryButton(if(busy)"正在加入…" else "用链接加入",enabled=link.isNotBlank()&&!busy,modifier=Modifier.fillMaxWidth(),onClick={tasks.run{busy=true;try{val target=withContext(Dispatchers.IO){Api.joinSpace(link,registry.all())};registry.add(target);groups=registry.all();link="";joining=false;tasks.message("已加入${target.groupTitle()}")}finally{busy=false}}})
        Text("可以同时加入多个组，加入新组不会退出已有的组。",fontSize=12.sp,color=Am.muted);Spacer(Modifier.height(24.dp))
    }}
}

@Composable
private fun AddAudioOption(label: String, hint: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Am.ink)
            Text(hint, fontSize = 12.sp, color = Am.muted)
        }
        Glyph("next", Am.faint, 18.dp)
    }
}

internal fun membershipConnectionError(group:Pairing,error:Exception):String {
    val reason=when {
        error is ApiException -> when(error.code){
            401,403 -> "加入凭证未被服务器接受（HTTP ${error.code}）"
            404 -> "服务器没有此接口（HTTP 404）"
            else -> "服务器返回错误（HTTP ${error.code}）"
        }
        generateSequence<Throwable>(error){it.cause}.any {it is javax.net.ssl.SSLException||it is java.security.cert.CertificateException} -> "证书验证失败，请核对服务器地址和邀请链接"
        error is java.net.SocketTimeoutException -> "连接超时"
        error is java.net.ConnectException -> "无法连接此地址"
        error is java.net.UnknownHostException -> "无法解析服务器地址"
        else -> "刷新失败（${error.javaClass.simpleName}）"
    }
    return "$reason\n当前地址：https://${group.host}:${group.port}\n当前显示的是上次成员状态。"
}
