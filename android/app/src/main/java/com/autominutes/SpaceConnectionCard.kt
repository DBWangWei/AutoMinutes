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
import androidx.compose.ui.unit.sp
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
    var openedGroup by remember {mutableStateOf<Pairing?>(null)}
    DisposableEffect(openedGroup){onDetailVisible(openedGroup!=null);onDispose {onDetailVisible(false)}}
    BackHandler(enabled=openedGroup!=null){openedGroup=null}
    openedGroup?.let { group ->
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=24.dp).height(48.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){TextButton(contentPadding=PaddingValues(0.dp),onClick={openedGroup=null}){Text("‹ 我的组")};Box{IconButton(modifier=Modifier.size(AppLayout.actionSlot),onClick={groupMenu=true}){ActionGlyph("more","组操作")};DropdownMenu(expanded=groupMenu,onDismissRequest={groupMenu=false}){if(group.memberStatus!="left")DropdownMenuItem(text={Text("退出组",color=MaterialTheme.colorScheme.error)},onClick={groupMenu=false;leaving=true})}}}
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
    val visibleGroups=groups.filter {if(showLeft)it.memberStatus=="left" else it.memberStatus !in setOf("left","deleted")}
    Column(Modifier.fillMaxSize().padding(horizontal=24.dp)) {
        Row(Modifier.fillMaxWidth().padding(top=8.dp,bottom=8.dp).heightIn(min=AppLayout.headerHeight),verticalAlignment=Alignment.CenterVertically){
            Text(if(showLeft)"已退出的组" else "我的组",modifier=Modifier.weight(1f).alignByBaseline(),fontSize=30.sp,lineHeight=36.sp,fontWeight=FontWeight.SemiBold)
            TextButton(modifier=Modifier.height(AppLayout.actionSlot).alignByBaseline(),contentPadding=PaddingValues(horizontal=12.dp),onClick={joining=true}){Text("＋ 加入",fontSize=16.sp,lineHeight=24.sp)}
            Box{IconButton(modifier=Modifier.size(AppLayout.actionSlot).offset(y=(-4).dp),onClick={listMenu=true}){ActionGlyph("more","组菜单")};DropdownMenu(expanded=listMenu,onDismissRequest={listMenu=false}){
                DropdownMenuItem(enabled=!busy,text={Text(if(busy)"刷新中…" else "刷新成员状态")},onClick={listMenu=false;tasks.run{busy=true;try{refresh()}finally{busy=false}}})
                if(groups.any {it.memberStatus=="left"})DropdownMenuItem(text={Text(if(showLeft)"我的组" else "已退出的组")},onClick={listMenu=false;showLeft=!showLeft})
            }}
        }
        LazyColumn(Modifier.weight(1f)) {
            if(visibleGroups.isEmpty())item{Column(Modifier.fillMaxWidth().padding(vertical=50.dp),horizontalAlignment=Alignment.CenterHorizontally){Text(if(showLeft)"没有已退出的组" else "还没有加入组",style=MaterialTheme.typography.titleMedium);Text("使用老师提供的二维码或邀请链接。",color=MaterialTheme.colorScheme.onSurfaceVariant)}}
            items(visibleGroups,key={it.token}){group->
                Row(Modifier.fillMaxWidth().clickable {openedGroup=group}.heightIn(min=72.dp).padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(AppLayout.listGap),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.width(AppLayout.leadingSlot).height(48.dp),contentAlignment=Alignment.Center){NavGlyph("groups")}
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Text(group.groupTitle(),fontSize=18.sp,lineHeight=26.sp,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                        val subtitle=listOfNotNull(group.teacherName,group.groupParents().takeIf {it.isNotBlank()}).joinToString(" · ")
                        if(subtitle.isNotBlank())Text(subtitle,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if(group.memberStatus=="closed")Text("已关闭",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        statuses[group.token]?.let {detail->Text("连接异常 · 查看原因",modifier=Modifier.clickable {connectionDetails=detail}.padding(vertical=4.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)}
                    }
                    Box(Modifier.size(AppLayout.actionSlot),contentAlignment=Alignment.Center){ActionGlyph("next")}
                }
                HorizontalDivider(Modifier.padding(start=AppLayout.leadingSlot+AppLayout.listGap,end=AppLayout.actionSlot/2),color=MaterialTheme.colorScheme.outlineVariant)

            }
        }
    }
    connectionDetails?.let {detail->AlertDialog(onDismissRequest={connectionDetails=null},title={Text("连接状态")},text={Text(detail)},confirmButton={TextButton(onClick={connectionDetails=null}){Text("关闭")}})}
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
