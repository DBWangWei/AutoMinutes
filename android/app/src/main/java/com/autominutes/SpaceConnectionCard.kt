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

@Composable fun SpaceConnectionCard(incomingUri: String?,tasks: UiTasks,onInvitationConsumed:()->Unit,entries:List<Entry>,repo:Repository) {
    val context=LocalContext.current;val registry=remember {GroupMemberships(context)}
    var groups by remember {mutableStateOf(registry.all())};var statuses by remember {mutableStateOf(mapOf<String,String>())}
    var joining by remember {mutableStateOf(false)};var link by remember {mutableStateOf("")};var busy by remember {mutableStateOf(false)}
    var openedGroup by remember {mutableStateOf<Pairing?>(null)}
    BackHandler(enabled=openedGroup!=null){openedGroup=null}
    openedGroup?.let { group ->
        Column(Modifier.fillMaxSize()) {
            TextButton(onClick={openedGroup=null},modifier=Modifier.padding(start=16.dp)){Text("‹ 我的组")}
            UploadHistoryScreen(entries,repo,tasks,group)
        }
        return
    }
    val scanner=rememberLauncherForActivityResult(ScanContract()){result->result.contents?.let {link=it;joining=true}}
    suspend fun refresh(){
        val updated=groups.map {group->
            try {val value=withContext(Dispatchers.IO){Api(group).request("GET","/v1/spaces/membership")};val target=group.copy(spaceTitle=value.getString("path"),groupName=null,discussionTitle=null,teacherName=value.stringOrNull("teacherName"),memberStatus=value.getString("status"));registry.update(target);statuses=statuses-(group.token);target}
            catch(_:Exception){statuses=statuses+(group.token to "暂时无法连接，显示上次成员状态");group}
        };groups=updated
    }
    LaunchedEffect(Unit){refresh()}
    LaunchedEffect(incomingUri){if(incomingUri?.startsWith("autominutes://join")==true){link=incomingUri;joining=true;onInvitationConsumed()}}
    Column(Modifier.fillMaxSize().padding(horizontal=24.dp)) {
        Row(Modifier.fillMaxWidth().padding(top=28.dp,bottom=22.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Heading("我的组");TextButton(onClick={joining=true}){Text("＋ 加入")}}
        LazyColumn(Modifier.weight(1f)) {
            if(groups.isEmpty())item{Column(Modifier.fillMaxWidth().padding(vertical=50.dp),horizontalAlignment=Alignment.CenterHorizontally){Text("还没有加入组",style=MaterialTheme.typography.titleMedium);Text("使用老师提供的二维码或邀请链接。",color=MaterialTheme.colorScheme.onSurfaceVariant)}}
            items(groups,key={it.token}){group->
                Row(Modifier.fillMaxWidth().clickable {openedGroup=group}.padding(vertical=20.dp),horizontalArrangement=Arrangement.spacedBy(14.dp),verticalAlignment=Alignment.Top){NavGlyph("groups");Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){Text(group.groupTitle(),style=MaterialTheme.typography.titleMedium);if(group.groupParents().isNotBlank())Text(group.groupParents(),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);Text(group.teacherName?:group.host,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);statuses[group.token]?.let {Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}};Text(when(group.memberStatus){"joined"->"✓ 已加入";"closed"->"已关闭";else->"组已删除"},style=MaterialTheme.typography.labelMedium,color=if(group.memberStatus=="joined")MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)};HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
            }
        }
        Column(Modifier.fillMaxWidth().padding(vertical=18.dp),horizontalAlignment=Alignment.CenterHorizontally){TextButton(enabled=!busy,onClick={tasks.run{busy=true;try{refresh()}finally{busy=false}}}){Text(if(busy)"正在检查…" else "刷新成员状态")};Text("可以同时加入多个组，上传时再选择目标。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
    }
    if(joining)ModalBottomSheet(onDismissRequest={joining=false}){Column(Modifier.fillMaxWidth().padding(horizontal=24.dp),verticalArrangement=Arrangement.spacedBy(18.dp)){
        Text("加入组",style=MaterialTheme.typography.headlineSmall)
        OutlinedButton(onClick={scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("扫描老师提供的组邀请二维码").setBeepEnabled(false).setOrientationLocked(false))},enabled=!busy,modifier=Modifier.fillMaxWidth().height(50.dp)){Text("扫码加入")}
        OutlinedTextField(link,{link=it},label={Text("或粘贴邀请链接")},maxLines=3,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        Button(enabled=link.isNotBlank()&&!busy,onClick={tasks.run{busy=true;try{val target=withContext(Dispatchers.IO){Api.joinSpace(link,registry.all())};registry.add(target);groups=registry.all();link="";joining=false;tasks.message("已加入${target.groupTitle()}")}finally{busy=false}}},modifier=Modifier.fillMaxWidth().height(50.dp)){Text(if(busy)"正在加入…" else "加入组")}
        Text("加入新组不会退出已有的组。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);Spacer(Modifier.height(24.dp))
    }}
}
