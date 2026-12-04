package com.autominutes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable fun PersonalTranscriptionDialog(entry: Entry,repo: Repository,tasks: UiTasks,onDismiss:()->Unit) {
    val context=LocalContext.current
    val memberships=remember { GroupMemberships(context).all().filter { it.memberStatus=="joined" } }
    // Reuse the same membership for this server so its temporary personal identity stays stable.
    val previous=remember { PairingStore(context,"personal-source.enc").load() }
    val source=remember { memberships.firstOrNull { it.token==previous?.token } ?: memberships.firstOrNull() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest={if(!busy)onDismiss()},title={Text("生成文字稿")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text("将录音上传到服务器转写，仅自己可见，不分享到任何组。")
            if(source==null) Text("请先加入一个组，再生成文字稿。")
            error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        }
    },confirmButton={TextButton(enabled=!busy&&source!=null,onClick={
        busy=true
        tasks.run {
            try {
                withContext(Dispatchers.IO) {
                    val selected=requireNotNull(source)
                    val value=Api(selected).request("POST","/v1/spaces/personal/authorize",JSONObject())
                    val target=selected.copy(token=value.getString("deviceToken"),spaceId=value.getString("personalId"),
                        spaceTitle="个人文字稿",groupName=null,discussionId=null,discussionTitle=null,teacherName=null,memberStatus="joined")
                    PairingStore(context,"personal-source.enc").save(selected)
                    PairingStore(context,"personal.enc").save(target)
                    repo.entries.value.forEach { e ->
                        val store=PairingStore(context,"destination-${e.id}.enc")
                        val old=store.load()
                        if(old!=null&&old.spaceId==target.spaceId&&old.host==target.host&&old.port==target.port) store.save(target)
                    }
                    val delivery=requestDelivery(context,repo,entry.id,target)
                    SyncWorker.enqueue(context,delivery,true)
                }
                onDismiss();tasks.message("已加入个人转写队列")
            } catch(e: Exception) {
                if(e is kotlinx.coroutines.CancellationException)throw e
                error=e.message ?: "暂时无法提交，请重试"
            } finally {busy=false}
        }
    }){Text(if(busy)"正在提交…" else "上传并转写")}},dismissButton={TextButton(onClick=onDismiss,enabled=!busy){Text("取消")}})
}
