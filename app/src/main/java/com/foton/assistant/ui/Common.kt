package com.foton.assistant.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.foton.assistant.overlay.PixelOrbRenderer
import com.foton.assistant.ui.theme.FotonGreen
import com.foton.assistant.ui.theme.FotonMuted
import com.foton.assistant.ui.theme.FotonRed
import kotlinx.coroutines.delay
import kotlin.math.sin

/** Счётчик, растущий при каждом возврате на экран: повод перепроверить разрешения. */
@Composable
fun rememberResumeTick(): Int {
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return tick
}

@Composable
fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
fun StatusLine(ok: Boolean, text: String, optional: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val color = when {
            ok -> FotonGreen
            optional -> FotonMuted
            else -> FotonRed
        }
        Text(if (ok) "■" else "□", color = color)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Живое превью пиксельного круга в приложении (тот же рендерер, что и в оверлее). */
@Composable
fun PixelOrbPreview(size: Dp, speaking: Boolean, thinking: Boolean, modifier: Modifier = Modifier) {
    val renderer = remember { PixelOrbRenderer().also { it.show() } }
    val grid = PixelOrbRenderer.GRID
    val bitmap = remember { Bitmap.createBitmap(grid, grid, Bitmap.Config.ARGB_8888) }
    var frame by remember { mutableIntStateOf(0) }
    var t by remember { mutableStateOf(0f) }

    LaunchedEffect(speaking) {
        renderer.voice.speaking = speaking
        if (!speaking) { renderer.voice.level = 0f; renderer.voice.pitchHz = 0f }
    }
    LaunchedEffect(thinking) { renderer.setThinking(thinking) }
    LaunchedEffect(Unit) {
        while (true) {
            t += PixelOrbRenderer.FRAME_MS / 1000f
            if (renderer.voice.speaking) {
                // Имитация голоса для превью: громкость и тон «гуляют».
                renderer.voice.level = (0.55f + 0.4f * sin(t * 3.1f)).coerceIn(0f, 1f)
                renderer.voice.pitchHz = 160f + 90f * sin(t * 0.9f)
            }
            if (renderer.mode == PixelOrbRenderer.Mode.HIDDEN) renderer.show()
            renderer.step(PixelOrbRenderer.FRAME_MS / 1000f)
            bitmap.setPixels(renderer.pixels, 0, grid, 0, 0, grid, grid)
            frame++
            delay(PixelOrbRenderer.FRAME_MS)
        }
    }
    val image = remember { bitmap.asImageBitmap() }
    Canvas(modifier.size(size)) {
        if (frame < 0) return@Canvas // чтение frame — перерисовка на каждый кадр
        drawImage(
            image,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(grid, grid),
            dstSize = IntSize(this.size.width.toInt(), this.size.height.toInt()),
            filterQuality = FilterQuality.None,
        )
    }
}
