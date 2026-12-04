package com.autominutes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable fun LiveTranscriptPanel(entry: Entry) {
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var result by remember(entry.id){mutableStateOf<JSONObject?>(null)}
    var offline by remember(entry.id){mutableStateOf(false)}
    val list=rememberLazyListState()
    val scope=rememberCoroutineScope()
    var following by remember(entry.id){mutableStateOf(true)}
    LaunchedEffect(entry.id,lifecycle) {
        val target=withContext(Dispatchers.IO){PairingStore(context,"destination-${entry.id}.enc").load()}
            ?: return@LaunchedEffect
        val cache=TranscriptCache(context,target,entry.remoteId)
        result=withContext(Dispatchers.IO){cache.read()}
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while(true) {
                try {
                    val value=withContext(Dispatchers.IO){Api(target).request("GET","/v1/spaces/captures/${entry.remoteId}/transcript")}
                    if(value.optString("status") in setOf("live","ready")) {
                        withContext(Dispatchers.IO){cache.write(value)}
                        result=value
                    }
                    offline=false
                } catch(e: Exception) {
                    if(e is kotlinx.coroutines.CancellationException) throw e
                    offline=true
                }
                delay(2000)
            }
        }
    }
    val segments=result?.optJSONArray("segments")?.objects().orEmpty()
    LaunchedEffect(list.isScrollInProgress) {
        if(list.isScrollInProgress) following=false
    }
    LaunchedEffect(segments.size) {
        if(following && segments.isNotEmpty()) list.scrollToItem(segments.lastIndex)
    }
    Box(Modifier.fillMaxSize().background(Am.panel,RoundedCornerShape(12.dp))) {
        LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(offline) item { Text("连接中断，录音继续。已识别的文字仍可查看。",fontSize=12.sp,color=Am.warn) }
            if(segments.isEmpty()) item { Text("等待识别…",fontSize=14.sp,color=Am.muted) }
            itemsIndexed(segments) { i,segment ->
                TranscriptTurn(null,(segment.optDouble("start")*1000).toLong(),segment.optString("text"),muted=i==segments.lastIndex)
            }
        }
        if(!following && segments.isNotEmpty()) Surface(onClick={scope.launch{list.scrollToItem(segments.lastIndex);following=true}},
            modifier=Modifier.align(Alignment.BottomEnd).padding(12.dp),shape=RoundedCornerShape(50),color=Color.White,
            border=androidx.compose.foundation.BorderStroke(1.dp,Am.lineStrong),shadowElevation=3.dp) {
            Text("回到最新 ↓",Modifier.padding(horizontal=12.dp,vertical=8.dp),fontSize=13.sp,fontWeight=FontWeight.SemiBold,color=Am.blueInk)
        }
    }
}
