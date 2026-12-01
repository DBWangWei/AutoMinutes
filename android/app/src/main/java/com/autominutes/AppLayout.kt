package com.autominutes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Shared 4/8 dp grid. Icons have a 24 dp drawing box inside a 48 dp action slot. */
object AppLayout {
    val pageInset = 24.dp
    val actionSlot = 48.dp
    val leadingSlot = 40.dp
    val listGap = 12.dp
    val headerHeight = 64.dp
}

@Composable fun ActionGlyph(kind:String,description:String?=null) {
    val color=MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(24.dp).then(if(description==null)Modifier else Modifier.semantics {contentDescription=description})) {
        fun point(x:Float,y:Float)=Offset(size.width*x/24,size.height*y/24)
        when(kind){
            "more" -> listOf(5f,12f,19f).forEach {drawCircle(color,1.7.dp.toPx(),point(12f,it))}
            "next" -> {drawLine(color,point(9f,6f),point(15f,12f),2.dp.toPx(),StrokeCap.Round);drawLine(color,point(15f,12f),point(9f,18f),2.dp.toPx(),StrokeCap.Round)}
            "back" -> {drawLine(color,point(15f,6f),point(9f,12f),2.dp.toPx(),StrokeCap.Round);drawLine(color,point(9f,12f),point(15f,18f),2.dp.toPx(),StrokeCap.Round)}
        }
    }
}
