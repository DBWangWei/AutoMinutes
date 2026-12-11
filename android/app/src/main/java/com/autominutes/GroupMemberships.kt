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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable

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
    ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),containerColor=Color.White) {
        Column(Modifier.fillMaxWidth()) {
            Text(title,Modifier.padding(horizontal=Am.gutter),fontSize=18.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
            Text(description+" · 手机原始音频会保留",Modifier.padding(horizontal=Am.gutter,vertical=4.dp),fontSize=13.sp,color=Am.muted)
            if(groups.size>5) OutlinedTextField(query,{query=it},placeholder={Text("搜索已加入的组…")},singleLine=true,shape=RoundedCornerShape(10.dp),
                modifier=Modifier.fillMaxWidth().padding(horizontal=Am.gutter,vertical=8.dp))
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max=360.dp)) {
                items(groups.filter {it.groupLabel().contains(query,true)},key={it.token}) {group ->
                    GroupOption(group,groups,selected?.token==group.token){selected=group}
                }
            }
            if(groups.isEmpty())Text("还没有加入组。请先到「组」页面扫码或打开邀请链接。",Modifier.padding(Am.gutter),fontSize=14.sp,color=Am.muted)
            Box(Modifier.padding(horizontal=Am.gutter,vertical=12.dp)) {
                PrimaryButton(selected?.let {"$confirmText ${it.groupTitle()}"}?:"选择一个组",onClick={selected?.let(onSelected)},enabled=selected!=null)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable private fun GroupOption(group: Pairing, peers: List<Pairing>, checked: Boolean, onClick: ()->Unit) {
    Row(Modifier.fillMaxWidth().selectable(checked,role=Role.RadioButton,onClick=onClick).heightIn(min=56.dp).padding(horizontal=Am.gutter,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        IconTile("folder",checked)
        Column(Modifier.weight(1f)) {
            Text(group.groupTitle(),fontSize=15.sp,fontWeight=FontWeight.Medium,color=Am.ink,maxLines=1,overflow=TextOverflow.Ellipsis)
            group.groupSubtitle(peers).takeIf(String::isNotBlank)?.let {Text(it,fontSize=12.sp,color=Am.muted,maxLines=1,overflow=TextOverflow.Ellipsis)}
        }
        RadioButton(checked,onClick=null,colors=RadioButtonDefaults.colors(selectedColor=Am.blue,unselectedColor=Am.lineStrong))
    }
}

/** Where the next recording goes. Groups are only offered for live delivery; live transcript only exists with a group. */
@Composable fun DestinationSheet(selected:Pairing?,liveTranscript:Boolean,onDismiss:()->Unit,onDone:(Pairing?,Boolean)->Unit) {
    val context=LocalContext.current
    val groups=remember {GroupMemberships(context).all().filter {it.memberStatus=="joined"}}
    var target by remember {mutableStateOf(selected)}
    var live by remember {mutableStateOf(liveTranscript)}
    ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),containerColor=Color.White) {
        Column(Modifier.fillMaxWidth()) {
            Text("录音去向",Modifier.padding(horizontal=Am.gutter),fontSize=18.sp,fontWeight=FontWeight.SemiBold,color=Am.ink)
            Text("开始前选好，录音过程中去向不变。",Modifier.padding(horizontal=Am.gutter,vertical=4.dp),fontSize=13.sp,color=Am.muted)
            Row(Modifier.fillMaxWidth().selectable(target==null,role=Role.RadioButton,onClick={target=null}).heightIn(min=56.dp).padding(horizontal=Am.gutter,vertical=10.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                IconTile("phone",false)
                Column(Modifier.weight(1f)) {
                    Text("仅保存在手机",fontSize=15.sp,fontWeight=FontWeight.Medium,color=Am.ink)
                    Text("录完后自己决定是否上传",fontSize=12.sp,color=Am.muted)
                }
                RadioButton(target==null,onClick=null,colors=RadioButtonDefaults.colors(selectedColor=Am.blue,unselectedColor=Am.lineStrong))
            }
            Text("边录边传到组",Modifier.padding(start=Am.gutter,top=8.dp,bottom=2.dp),fontSize=12.sp,fontWeight=FontWeight.SemiBold,color=Am.muted)
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max=300.dp)) {items(groups,key={it.token}){group->
                GroupOption(group,groups,target?.token==group.token){target=group}
            }}
            if(groups.isEmpty()) Text("还没有加入组。到「组」页面扫码加入后，就可以边录边传。",Modifier.padding(horizontal=Am.gutter,vertical=8.dp),fontSize=13.sp,color=Am.muted)
            if(target!=null) {
                HorizontalDivider(Modifier.padding(horizontal=Am.gutter,vertical=4.dp),color=Am.line)
                Row(Modifier.fillMaxWidth().toggleable(live,role=Role.Switch,onValueChange={live=it}).heightIn(min=56.dp).padding(horizontal=Am.gutter,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("实时转写",fontSize=15.sp,fontWeight=FontWeight.Medium,color=Am.ink)
                        Text("录音时在手机上显示文字，不影响音频上传",fontSize=12.sp,color=Am.muted)
                    }
                    Switch(live,onCheckedChange=null,colors=SwitchDefaults.colors(checkedTrackColor=Am.blue))
                }
            }
            Box(Modifier.padding(horizontal=Am.gutter,vertical=12.dp)) { PrimaryButton("完成",onClick={onDone(target,live)}) }
            Spacer(Modifier.height(12.dp))
        }
    }
}
