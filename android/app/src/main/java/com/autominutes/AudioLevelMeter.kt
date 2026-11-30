package com.autominutes

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.log10

@Composable
fun AudioLevelMeter(level: Float, paused: Boolean) {
    // Logarithmic display makes ordinary speech visible without changing recorded audio.
    // This is relative digital amplitude, not a calibrated sound-pressure measurement.
    val amplitude=if(level.isFinite()) level.coerceIn(0f,1f) else 0f
    val target=if(paused || amplitude<=0f) 0f else
        ((20f*log10(amplitude)+60f)/60f).coerceIn(0f,1f)
    val animated by animateFloatAsState(target,tween(120),label="microphone-level")
    val displayed=if(paused) 0f else animated
    val active=MaterialTheme.colorScheme.primary
    val inactive=MaterialTheme.colorScheme.surfaceVariant
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("Microphone level",style=MaterialTheme.typography.labelMedium)
            Text(if(paused) "Paused" else "Live",style=MaterialTheme.typography.labelMedium)
        }
        Canvas(Modifier.fillMaxWidth().height(12.dp).semantics {
            contentDescription=if(paused) "Microphone level paused" else "Live microphone level"
        }) {
            val count=32
            val gap=3.dp.toPx()
            val width=((size.width-gap*(count-1))/count).coerceAtLeast(0f)
            val lit=ceil(displayed*count).toInt()
            repeat(count) { index ->
                drawRoundRect(if(index<lit) active else inactive,
                    topLeft=Offset(index*(width+gap),0f),size=Size(width,size.height),
                    cornerRadius=CornerRadius(2.dp.toPx()))
            }
        }
    }
}
