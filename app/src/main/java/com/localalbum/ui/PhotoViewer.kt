package com.localalbum.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localalbum.data.Photo
import kotlin.math.roundToInt

/** 在组内切换时沿用倍率和查看位置，方便对照连拍的同一区域。不改变原图和勾选项。 */
@Composable
internal fun ZoomPhoto(uri: String, generation: Long, photo: Photo?, modifier: Modifier) {
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }

    fun bound(point: Offset, zoom: Float): Offset {
        val width = viewport.width.toFloat()
        val height = viewport.height.toFloat()
        if (zoom <= 1f || width == 0f || height == 0f) return Offset.Zero
        val ratio = if (photo != null && photo.width > 0 && photo.height > 0) {
            photo.width.toFloat() / photo.height
        } else width / height
        val dx = ((minOf(width, height * ratio) * zoom - width) / 2f).coerceAtLeast(0f)
        val dy = ((minOf(height, width / ratio) * zoom - height) / 2f).coerceAtLeast(0f)
        return Offset(point.x.coerceIn(-dx, dx), point.y.coerceIn(-dy, dy))
    }
    fun transform(center: Offset, delta: Offset, factor: Float) {
        val newScale = (scale * factor).coerceIn(1f, 6f)
        val anchor = center - Offset(viewport.width / 2f, viewport.height / 2f)
        pan = bound(anchor + (pan - anchor) * (newScale / scale) + delta, newScale)
        scale = newScale
    }
    fun reset() {
        scale = 1f
        pan = Offset.Zero
    }
    LaunchedEffect(uri, viewport) { pan = bound(pan, scale) }
    Box(modifier.clipToBounds().background(Ground).testTag("zoom-photo")
        .onSizeChanged { viewport = it }
        .semantics {
            stateDescription = "预览倍率 ${(scale * 100).roundToInt()}%"
            customActions = listOf(
                CustomAccessibilityAction("放大照片") {
                    transform(Offset(viewport.width / 2f, viewport.height / 2f), Offset.Zero, 2f)
                    true
                },
                CustomAccessibilityAction("重置缩放") { reset(); true }
            )
        }
        .pointerInput(uri) {
            detectTapGestures(onDoubleTap = { point ->
                if (scale > 1f) reset() else transform(point, Offset.Zero, 2.5f)
            })
        }
        .pointerInput(uri) {
            detectTransformGestures { center, delta, factor, _ -> transform(center, delta, factor) }
        }) {
        LocalPhoto(uri, generation, Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationX = pan.x
            translationY = pan.y
        }, full = true, description = "照片预览")
    }
}

@Composable
internal fun CompareControls(index: Int, count: Int, kept: Boolean, checked: Boolean, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { change((index + count - 1) % count) }) { Text("上一张") }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${index + 1} / $count", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(when {
                checked -> "已勾选"
                kept -> "建议保留"
                else -> "未勾选"
            }, color = if (checked) Red else Pine, fontSize = 13.sp)
        }
        TextButton(onClick = { change((index + 1) % count) }) { Text("下一张") }
    }
}
