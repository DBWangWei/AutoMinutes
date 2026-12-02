@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.autominutes

import android.content.Context
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

class GroupMemberships(private val context: Context) {
    private fun name(p: Pairing)="membership-${java.security.MessageDigest.getInstance("SHA-256").digest(p.token.toByteArray()).joinToString("") { "%02x".format(it) }}.enc"
    fun add(p: Pairing) { PairingStore(context,name(p)).save(p) }
    fun update(p: Pairing) = add(p)
    fun all(): List<Pairing> {
        val legacy=PairingStore(context,"space.enc")
        legacy.load()?.let { add(it);legacy.clear() }
        return context.filesDir.listFiles().orEmpty().filter { it.name.startsWith("membership-") && it.name.endsWith(".enc") }
            .mapNotNull { PairingStore(context,it.name).load() }.distinctBy { it.token }.sortedBy { it.groupLabel() }
    }
}
fun Pairing.groupLabel()=listOfNotNull(spaceTitle,groupName,discussionTitle).joinToString(" / ")
fun Pairing.groupTitle()=groupLabel().split(" / ").lastOrNull().orEmpty()
fun Pairing.groupParents()=groupLabel().split(" / ").dropLast(1).joinToString(" / ")

fun Pairing.groupSubtitle(groups: List<Pairing>): String {
    val parents = groupParents()
    val peers = groups.filter {
        it.token != token && it.groupTitle() == groupTitle() &&
            it.teacherName == teacherName && it.groupParents() == parents
    }
    val location = when {
        peers.any { it.host != host || it.port != port } -> if (port == 443) host else "$host:$port"
        peers.any { it.spaceId != spaceId } -> spaceId?.takeLast(6)?.let { "组编号 $it" }
        else -> null
    }
    return listOfNotNull(teacherName, parents.takeIf(String::isNotBlank), location).joinToString(" · ")
}

@Composable fun GroupSelectionSheet(title: String="上传到哪个组？",description: String,confirmText: String="上传到",onDismiss: ()->Unit,onSelected: (Pairing)->Unit) {
    val context=LocalContext.current
    val groups=remember { GroupMemberships(context).all().filter { it.memberStatus == "joined" } }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Pairing?>(null) }
    ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal=24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Text(title,style=MaterialTheme.typography.headlineSmall)
            Text(description,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(query,{query=it},placeholder={Text("搜索已加入的组…")},singleLine=true,modifier=Modifier.fillMaxWidth())
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max=320.dp)) {
                items(groups.filter {it.groupLabel().contains(query,true)},key={it.token}) {group ->

                    Row(Modifier.fillMaxWidth().selectable(selected?.token==group.token,role=Role.RadioButton,onClick={selected=group}).padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        RadioButton(selected?.token==group.token,onClick=null)
                        Column(Modifier.weight(1f)) {Text(group.groupTitle(),style=MaterialTheme.typography.titleMedium);if(group.groupParents().isNotBlank())Text(group.groupParents(),style=MaterialTheme.typography.bodySmall);group.groupSubtitle(groups).takeIf(String::isNotBlank)?.let {Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}}
                    };HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                }
            }
            if(groups.isEmpty())Text("还没有加入组，请先到「组」页面扫码或打开邀请链接。")
            Button(onClick={selected?.let(onSelected)},enabled=selected!=null,modifier=Modifier.fillMaxWidth().heightIn(min=AppLayout.actionSlot)) {Text(selected?.let {"$confirmText${it.groupTitle()}"}?:"请选择目标组")}
            Text("手机原始音频会保留。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable fun SyncDestinationSheet(selected:Pairing?,onDismiss:()->Unit,onSelected:(Pairing?)->Unit) {
    val context=LocalContext.current
    val groups=remember {GroupMemberships(context).all().filter {it.memberStatus=="joined"}}
    ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal=24.dp)) {
            Text("同步上传到",style=MaterialTheme.typography.headlineSmall)
            Row(Modifier.fillMaxWidth().selectable(selected==null,role=Role.RadioButton,onClick={onSelected(null)}).padding(vertical=16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){RadioButton(selected==null,onClick=null);Text("不上传，仅保存在本机")}
            HorizontalDivider()
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max=360.dp)) {items(groups,key={it.token}){group->
                Row(Modifier.fillMaxWidth().selectable(selected?.token==group.token,role=Role.RadioButton,onClick={onSelected(group)}).padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){RadioButton(selected?.token==group.token,onClick=null);Column {Text(group.groupTitle(),style=MaterialTheme.typography.titleMedium);group.groupSubtitle(groups).takeIf(String::isNotBlank)?.let {Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}}}
            }}
            Text(if(groups.isEmpty())"先到「组」页面加入组，即可同步上传。" else "选择后返回，点击开始录音才会上传。",Modifier.padding(vertical=24.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
