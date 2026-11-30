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
    val store=remember { PairingStore(context,"space.enc") }
    var space by remember { mutableStateOf(store.load()) }
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    LaunchedEffect(incomingUri) { if(incomingUri?.startsWith("autominutes://join")==true) link=incomingUri }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text("接收空间",style=MaterialTheme.typography.titleLarge)
            Text("连接实验室或老师的空间，用于组会、课堂和日常讨论。分组可选。")
            space?.let { target ->
                Text(target.spaceTitle.orEmpty(),style=MaterialTheme.typography.titleMedium)
                target.discussionTitle?.let { Text("讨论 · $it") }
                target.groupName?.let { Text("小组 · $it") }
                Text("已加入 · ${target.host}",style=MaterialTheme.typography.bodySmall)
                Row {
                    TextButton(enabled=!busy,onClick={ tasks.run {
                        busy=true
                        try {
                            withContext(Dispatchers.IO) { Api(target).request("POST","/v1/spaces/heartbeat",JSONObject().put("state","idle").put("recordedMs",0)) }
                            status="连接正常"
                        } finally { busy=false }
                    } }) { Text("检查连接") }
                    TextButton(enabled=!busy,onClick={ store.clear();space=null;status="" }) { Text("退出空间") }
                }
            }
            if(space==null || link.isNotBlank()) {
                OutlinedTextField(link,{ link=it },label={ Text("邀请链接") },maxLines=2,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())
                Button(enabled=!busy && link.isNotBlank(),onClick={ tasks.run {
                    busy=true
                    try {
                        val joined=withContext(Dispatchers.IO) { Api.joinSpace(link).also(store::save) }
                        space=joined;link="";status="已加入接收空间"
                    } finally { busy=false }
                } }) { Text(if(busy) "正在加入…" else if(space==null) "加入空间" else "使用这份邀请") }
            }
            if(status.isNotBlank()) Text(status)
        }
    }
}
