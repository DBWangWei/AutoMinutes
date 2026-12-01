package com.autominutes

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable fun SpaceConnectionCard(incomingUri: String?, tasks: UiTasks) {
    val context=LocalContext.current
    val registry=remember { GroupMemberships(context) }
    var groups by remember { mutableStateOf(registry.all()) }
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var statuses by remember { mutableStateOf(mapOf<String,String>()) }
    var records by remember { mutableStateOf(listOf<Pair<Pairing,JSONObject>>()) }
    var deleting by remember { mutableStateOf<Pair<Pairing,JSONObject>?>(null) }
    suspend fun refresh() {
        val found=mutableListOf<Pair<Pairing,JSONObject>>()
        for(group in groups) {
            try {
                val result=withContext(Dispatchers.IO) { Api(group).request("GET","/v1/spaces/membership") to Api(group).request("GET","/v1/spaces/members/me/captures") }
                registry.update(group.copy(spaceTitle=result.first.getString("path"),groupName=null,discussionTitle=null))
                val state=when(result.first.getString("status")) { "joined"->"已加入";"closed"->"已关闭";else->"组已删除" }
                statuses=statuses+(group.token to "$state · ${result.first.getString("path")}")
                result.second.getJSONArray("captures").objects().forEach { found.add(group to it) }
            } catch(e: Exception) { statuses=statuses+(group.token to "暂时无法确认：${e.message}") }
        }
        records=found
    }
    LaunchedEffect(incomingUri) { if(incomingUri?.startsWith("autominutes://join")==true) link=incomingUri }
    LaunchedEffect(groups) { refresh() }
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("我加入的组",style=MaterialTheme.typography.titleLarge)
        groups.forEach { group -> Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp)) {
            Text(group.groupLabel(),style=MaterialTheme.typography.titleMedium)
            Text(statuses[group.token] ?: "正在检查成员状态…",style=MaterialTheme.typography.bodySmall)
        } } }
        if(groups.isEmpty()) Text("尚未加入组。可以同时加入多个组，上传时选择目标。")
        OutlinedTextField(link,{link=it},label={Text("邀请链接")},maxLines=2,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
        Button(enabled=!busy && link.isNotBlank(),onClick={tasks.run {
            busy=true
            try { withContext(Dispatchers.IO) { registry.add(Api.joinSpace(link,registry.all())) };groups=registry.all();link="" } finally { busy=false }
        }}) {Text("加入组")}
        OutlinedButton(enabled=!busy,onClick={tasks.run {busy=true;try {refresh()} finally {busy=false}}}) {Text("刷新成员状态与上传记录")}
        Text("我的上传记录",style=MaterialTheme.typography.titleLarge)
        Text("删除服务器上传不会删除手机原始音频。",style=MaterialTheme.typography.bodySmall)
        records.sortedByDescending { it.second.optString("createdAt") }.forEach { pair ->
            val record=pair.second
            Card(Modifier.fillMaxWidth()) {Column(Modifier.padding(16.dp)) {
                Text(record.optString("title"));Text(pair.first.groupLabel(),style=MaterialTheme.typography.bodySmall)
                Text(record.optString("createdAt").take(19)+" · "+if(record.optString("status")=="deleted") "已删除" else statusLabel(record.optString("status")))
                if(record.optString("status")!="deleted") TextButton(onClick={deleting=pair}) {Text("撤销 / 删除上传")}
            }}
        }
    }
    deleting?.let { pair -> AlertDialog(onDismissRequest={deleting=null},title={Text("删除服务器上传？")},text={Text("服务器上的这份音频将永久删除；本地音频保留。离线时会排队重试。正在录音时请先结束录音。")},confirmButton={TextButton(onClick={tasks.run {
        val id=pair.second.getString("id")
        val local=Repository.get(context).entries.value.firstOrNull {it.remoteId==id}
        check(local?.isDraft!=true) {"请先结束录音再撤销上传。"}
        queueWithdrawal(context,pair.first,id,local?.id)
        deleting=null;tasks.message("删除已排队，完成后刷新查看。")
    }}) {Text("删除上传")}},dismissButton={TextButton(onClick={deleting=null}) {Text("取消")}}) }
}
