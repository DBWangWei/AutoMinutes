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
            "wave" -> listOf(5f to 5f, 9f to 9f, 13f to 14f, 17f to 8f, 21f to 4f).forEach { (x,h) ->
                drawLine(color,point(x,12f-h/2),point(x,12f+h/2),2.dp.toPx(),StrokeCap.Round)
            }
            "back" -> {drawLine(color,point(15f,6f),point(9f,12f),2.dp.toPx(),StrokeCap.Round);drawLine(color,point(9f,12f),point(15f,18f),2.dp.toPx(),StrokeCap.Round)}
        }
    }
}

@Composable
fun DetailBar(backLabel: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        androidx.compose.material3.IconButton(modifier = Modifier.size(AppLayout.actionSlot), onClick = onBack) {
            Glyph("back", Am.ink, 24.dp, "返回")
        }
        androidx.compose.material3.Text(
            backLabel, Modifier.weight(1f).padding(start = 4.dp), fontSize = androidx.compose.ui.unit.TextUnit(17f, androidx.compose.ui.unit.TextUnitType.Sp),
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = Am.ink,
            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
        actions()
    }
}
