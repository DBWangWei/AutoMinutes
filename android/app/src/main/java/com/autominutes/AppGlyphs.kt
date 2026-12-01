package com.autominutes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme

@Composable fun RecordGlyph() {
    Canvas(Modifier.size(40.dp).semantics { contentDescription="开始录音" }) {
        drawRoundRect(Color.White,Offset(size.width*.33f,0f),Size(size.width*.34f,size.height*.62f),CornerRadius(size.width*.17f))
        drawArc(Color.White,0f,180f,false,Offset(size.width*.14f,size.height*.24f),Size(size.width*.72f,size.height*.56f),style=Stroke(3.dp.toPx()))
        drawLine(Color.White,Offset(size.width*.5f,size.height*.8f),Offset(size.width*.5f,size.height),3.dp.toPx())
    }
}
@Composable fun NavGlyph(name: String) {
    val color=MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(24.dp)) {
        val w=size.width;val h=size.height;val stroke=Stroke(1.8.dp.toPx())
        when(name) {
            "Record", "recordings" -> {drawCircle(color,style=stroke);drawCircle(color,radius=w*.18f)}
            "Recordings" -> {
                drawRoundRect(color,Offset(w*.12f,h*.06f),Size(w*.76f,h*.88f),CornerRadius(3.dp.toPx()),style=stroke)
                for(i in 1..3) drawLine(color,Offset(w*.3f,h*i*.23f),Offset(w*.7f,h*i*.23f),1.8.dp.toPx())
            }
            "groups" -> {
                drawRoundRect(color,Offset(w*.08f,h*.28f),Size(w*.84f,h*.58f),CornerRadius(2.dp.toPx()),style=stroke)
                drawLine(color,Offset(w*.1f,h*.28f),Offset(w*.1f,h*.14f),1.8.dp.toPx())
                drawLine(color,Offset(w*.1f,h*.14f),Offset(w*.44f,h*.14f),1.8.dp.toPx())
                drawLine(color,Offset(w*.44f,h*.14f),Offset(w*.52f,h*.28f),1.8.dp.toPx())
            }
            else -> {
                drawLine(color,Offset(w*.5f,h*.7f),Offset(w*.5f,h*.12f),1.8.dp.toPx())
                drawLine(color,Offset(w*.5f,h*.12f),Offset(w*.27f,h*.36f),1.8.dp.toPx())
                drawLine(color,Offset(w*.5f,h*.12f),Offset(w*.73f,h*.36f),1.8.dp.toPx())
                drawLine(color,Offset(w*.15f,h*.65f),Offset(w*.15f,h*.88f),1.8.dp.toPx())
                drawLine(color,Offset(w*.15f,h*.88f),Offset(w*.85f,h*.88f),1.8.dp.toPx())
                drawLine(color,Offset(w*.85f,h*.65f),Offset(w*.85f,h*.88f),1.8.dp.toPx())
            }
        }
    }
}
