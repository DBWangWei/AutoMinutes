@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.autominutes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun SpaceConnectionCard(incomingUri: String?,tasks: UiTasks,onInvitationConsumed:()->Unit,entries:List<Entry>,repo:Repository,onPrepareRecording:(Pairing)->Unit,onDetailVisible:(Boolean)->Unit) {
    val context=LocalContext.current;val registry=remember {GroupMemberships(context)}
    var groups by remember {mutableStateOf(registry.all())};var statuses by remember {mutableStateOf(mapOf<String,String>())}
    var joining by remember {mutableStateOf(false)};var link by remember {mutableStateOf("")};var busy by remember {mutableStateOf(false)}
    var showLeft by remember {mutableStateOf(false)}
    var groupMenu by remember {mutableStateOf(false)}
    var leaving by remember {mutableStateOf(false)}
    var adding by remember {mutableStateOf(false)}
    var picking by remember {mutableStateOf(false)}
    var chosen by remember {mutableStateOf(setOf<String>())}
    var openedGroup by remember {mutableStateOf<Pairing?>(null)}
    DisposableEffect(openedGroup){onDetailVisible(openedGroup!=null);onDispose {onDetailVisible(false)}}
    BackHandler(enabled=openedGroup!=null){openedGroup=null}
    openedGroup?.let { group ->
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalArrangement=Arrangement.SpaceBetween){TextButton(onClick={openedGroup=null}){Text("‹ 我的组")};Box{TextButton(onClick={groupMenu=true}){Text("⋮")};DropdownMenu(expanded=groupMenu,onDismissRequest={groupMenu=false}){if(group.memberStatus!="left")DropdownMenuItem(text={Text("退出组",color=MaterialTheme.colorScheme.error)},onClick={groupMenu=false;leaving=true})}}}
            UploadHistoryScreen(entries,repo,tasks,group,onAdd=if(group.memberStatus=="joined")({adding=true}) else null)
        }
        if(leaving)AlertDialog(onDismissRequest={leaving=false},title={Text("退出${group.groupTitle()}？")},text={Text("已上传内容保留，仍可在已退出的组中查看和撤回。本地录音不会删除。")},confirmButton={TextButton(onClick={tasks.run{check(entries.none {it.destinationId==group.spaceId&&!it.isLocalOnly&&(!it.audioVerified||it.deletePending)}){"请先完成或撤回未完成的上传，再退出组。"};withContext(Dispatchers.IO){Api(group).request("POST","/v1/spaces/membership/leave",org.json.JSONObject())};val target=group.copy(memberStatus="left");registry.update(target);groups=registry.all();openedGroup=null;leaving=false;tasks.message("已退出组")}}){Text("退出组")}},dismissButton={TextButton(onClick={leaving=false}){Text("取消")}})
        if(adding)ModalBottomSheet(onDismissRequest={adding=false}){Column(Modifier.padding(24.dp)){Text("添加音频",style=MaterialTheme.typography.headlineSmall);TextButton(onClick={adding=false;picking=true;chosen=emptySet()}){Text("选择已有音频")};TextButton(onClick={adding=false;onPrepareRecording(group)}){Text("边录边传")}}}
        if(picking)ModalBottomSheet(onDismissRequest={picking=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){Column(Modifier.padding(24.dp)){Text("选择音频",style=MaterialTheme.typography.headlineSmall);Text("上传到：${group.groupTitle()}",Modifier.padding(vertical=12.dp));LazyColumn(Modifier.heightIn(max=360.dp)){items(entries.filter {it.sourceRecordingId==null&&!it.localAudioRemoved&&it.canUpload},key={it.id}){entry->Row(Modifier.fillMaxWidth().clickable {chosen=if(entry.id in chosen)chosen-entry.id else chosen+entry.id}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){Checkbox(entry.id in chosen,onCheckedChange={chosen=if(it)chosen+entry.id else chosen-entry.id});Column{Text(entry.title);Text(formatTime(entry.durationMs),style=MaterialTheme.typography.bodySmall)}}}};Button(enabled=chosen.isNotEmpty(),onClick={val ids=chosen.toList();picking=false;tasks.run{withContext(Dispatchers.IO){ids.forEach{val id=requestDelivery(context,repo,it,group);SyncWorker.enqueue(context,id,true)}};tasks.message("已加入上传队列")}},modifier=Modifier.fillMaxWidth()){Text("上传 ${chosen.size} 条音频")}}}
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
    Column(Modifier.fillMaxSize().padding(horizontal=24.dp)) {
        Row(Modifier.fillMaxWidth().padding(top=28.dp,bottom=22.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Heading(if(showLeft)"已退出的组" else "我的组");TextButton(onClick={joining=true}){Text("＋ 加入")}}
        LazyColumn(Modifier.weight(1f)) {
            if(groups.isEmpty())item{Column(Modifier.fillMaxWidth().padding(vertical=50.dp),horizontalAlignment=Alignment.CenterHorizontally){Text("还没有加入组",style=MaterialTheme.typography.titleMedium);Text("使用老师提供的二维码或邀请链接。",color=MaterialTheme.colorScheme.onSurfaceVariant)}}
            items(groups.filter {if(showLeft)it.memberStatus=="left" else it.memberStatus!="left"},key={it.token}){group->
                Row(Modifier.fillMaxWidth().clickable {openedGroup=group}.padding(vertical=20.dp),horizontalArrangement=Arrangement.spacedBy(14.dp),verticalAlignment=Alignment.Top){NavGlyph("groups");Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){Text(group.groupTitle(),style=MaterialTheme.typography.titleMedium);if(group.groupParents().isNotBlank())Text(group.groupParents(),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);Text(group.teacherName?:group.host,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);statuses[group.token]?.let {Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}};Text(when(group.memberStatus){"joined"->"›";"left"->"已退出";"closed"->"已关闭";else->"组已删除"},style=MaterialTheme.typography.labelMedium,color=if(group.memberStatus=="joined")MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)};HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
            }
        }
        if(groups.any {it.memberStatus=="left"})TextButton(onClick={showLeft=!showLeft}){Text(if(showLeft)"‹ 我的组" else "已退出的组 ›")}
        Column(Modifier.fillMaxWidth().padding(vertical=18.dp),horizontalAlignment=Alignment.CenterHorizontally){TextButton(enabled=!busy,onClick={tasks.run{busy=true;try{refresh()}finally{busy=false}}}){Text(if(busy)"正在检查…" else "刷新成员状态")}}
    }
    if(joining)ModalBottomSheet(onDismissRequest={joining=false}){Column(Modifier.fillMaxWidth().padding(horizontal=24.dp),verticalArrangement=Arrangement.spacedBy(18.dp)){
        Text("加入组",style=MaterialTheme.typography.headlineSmall)
        OutlinedButton(onClick={scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("扫描老师提供的组邀请二维码").setBeepEnabled(false).setOrientationLocked(false))},enabled=!busy,modifier=Modifier.fillMaxWidth().height(50.dp)){Text("扫码加入")}
        OutlinedTextField(link,{link=it},label={Text("或粘贴邀请链接")},maxLines=3,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        Button(enabled=link.isNotBlank()&&!busy,onClick={tasks.run{busy=true;try{val target=withContext(Dispatchers.IO){Api.joinSpace(link,registry.all())};registry.add(target);groups=registry.all();link="";joining=false;tasks.message("已加入${target.groupTitle()}")}finally{busy=false}}},modifier=Modifier.fillMaxWidth().height(50.dp)){Text(if(busy)"正在加入…" else "加入组")}
        Text("加入新组不会退出已有的组。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);Spacer(Modifier.height(24.dp))
    }}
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
