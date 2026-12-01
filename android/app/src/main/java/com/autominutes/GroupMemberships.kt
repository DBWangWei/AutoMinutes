package com.autominutes

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

class GroupMemberships(private val context: Context) {
    private fun name(p: Pairing)="membership-${java.security.MessageDigest.getInstance("SHA-256").digest(p.token.toByteArray()).joinToString("") { "%02x".format(it) }}.enc"
    fun add(p: Pairing) { PairingStore(context,name(p)).save(p);PairingStore(context,"space.enc").save(p) }
    fun update(p: Pairing) {
        PairingStore(context,name(p)).save(p)
        if(PairingStore(context,"space.enc").load()?.token==p.token) PairingStore(context,"space.enc").save(p)
    }
    fun all(): List<Pairing> {
        PairingStore(context,"space.enc").load()?.let { PairingStore(context,name(it)).save(it) }
        return context.filesDir.listFiles().orEmpty().filter { it.name.startsWith("membership-") && it.name.endsWith(".enc") }.mapNotNull { PairingStore(context,it.name).load() }.distinctBy { it.token }
    }
}
fun Pairing.groupLabel()=listOfNotNull(spaceTitle,groupName,discussionTitle).joinToString(" / ")

@Composable fun GroupTargetPicker(enabled: Boolean=true) {
    val context=LocalContext.current
    val groups=GroupMemberships(context).all()
    var target by remember { mutableStateOf(PairingStore(context,"space.enc").load()) }
    var expanded by remember { mutableStateOf(false) }
    Column {
        OutlinedButton(enabled=enabled && groups.isNotEmpty(),onClick={expanded=true}) { Text("目标组：${target?.groupLabel() ?: "请先在组页面加入"}") }
        DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
            groups.forEach { group -> DropdownMenuItem(text={Text(group.groupLabel())},onClick={PairingStore(context,"space.enc").save(group);target=group;expanded=false}) }
        }
        if(groups.isEmpty()) Text("扫码或打开老师的邀请链接加入组。",style=MaterialTheme.typography.bodySmall)
    }
}
