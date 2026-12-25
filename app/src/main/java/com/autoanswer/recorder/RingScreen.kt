package com.autoanswer.recorder

import android.graphics.BitmapFactory
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * The incoming-call look. Used full screen by [IncomingCallActivity] and as a live preview in the settings
 * ([preview] = true: no gestures, no system-bar padding).
 */
@Composable
fun IncomingCallScreen(
    ui: RingUi,
    name: String,
    number: String,
    preview: Boolean,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val onBg = when (ui.bgMode) {
        BgMode.DYNAMIC -> cs.onSurface
        BgMode.COLOR -> if (Color(ui.bgColor).luminance() > 0.5f) Color.Black else Color.White
        else -> Color.White
    }
    val nameColor = if (ui.nameColor != 0) Color(ui.nameColor) else onBg
    val family = rememberRingFont(ui.fontPath)

    Box(modifier.fillMaxSize()) {
        RingBackground(ui)
        Column(
            Modifier
                .fillMaxSize()
                .then(if (preview) Modifier.padding(8.dp) else Modifier.safeDrawingPadding())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(if (preview) 10.dp else 28.dp))
            Text(
                "Incoming call",
                style = MaterialTheme.typography.labelLarge,
                color = onBg.copy(alpha = 0.8f),
                fontFamily = family,
            )
            Spacer(Modifier.weight(0.6f))
            if (ui.showAvatar) {
                val avatarShape = if (ui.preset == RingPreset.M3) BtnShape.COOKIE else BtnShape.CIRCLE
                Box(
                    Modifier
                        .size(if (preview) 84.dp else 124.dp)
                        .clip(PolarShape(avatarShape.radius))
                        .background(if (ui.bgMode == BgMode.DYNAMIC) cs.primaryContainer else Color.White.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        name.trim().firstOrNull()?.uppercase() ?: "?",
                        style = MaterialTheme.typography.displayMedium,
                        color = if (ui.bgMode == BgMode.DYNAMIC) cs.onPrimaryContainer else Color.White,
                        fontFamily = family,
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
            CallerName(ui, name, nameColor, family, preview)
            if (number.isNotBlank() && number != name) {
                Spacer(Modifier.height(6.dp))
                Text(number, style = MaterialTheme.typography.titleMedium, color = onBg.copy(alpha = 0.75f), fontFamily = family)
            }
            Spacer(Modifier.weight(1f))
            ButtonsRow(ui, preview, onAnswer, onReject, onBg)
            Spacer(Modifier.height(if (preview) 6.dp else 20.dp))
        }
    }
}

@Composable
private fun rememberRingFont(path: String?): FontFamily = remember(path) {
    if (path == null) FontFamily.Default
    else runCatching { FontFamily(Font(File(path))) }.getOrDefault(FontFamily.Default)
}

// ---------------------------------------------------------------------------------------------------- name

@Composable
private fun CallerName(ui: RingUi, name: String, color: Color, family: FontFamily, preview: Boolean) {
    val base = (if (preview) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall)
        .copy(fontFamily = family, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    when (ui.nameStyle) {
        NameStyle.PLAIN -> Text(name, style = base, color = color)
        NameStyle.GRADIENT -> Text(
            name,
            style = base.copy(brush = Brush.linearGradient(listOf(color, MaterialTheme.colorScheme.tertiary, color)))
        )
        NameStyle.GLASS -> GlassPanel { Text(name, style = base, color = color) }
    }
}

/** "Liquid glass": a translucent, softly lit pane with a bright rim. */
@Composable
fun GlassPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(36.dp)
    Box(
        modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.08f))))
            .drawBehind {
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.38f), Color.Transparent),
                        endY = size.height * 0.55f
                    ),
                    cornerRadius = CornerRadius(36.dp.toPx())
                )
            }
            .border(
                1.5.dp,
                Brush.linearGradient(listOf(Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.5f))),
                shape
            )
            .padding(horizontal = 28.dp, vertical = 14.dp)
    ) { content() }
}

// ---------------------------------------------------------------------------------------------------- background

@Composable
fun RingBackground(ui: RingUi) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize()) {
        when (ui.bgMode) {
            BgMode.DYNAMIC -> Box(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(cs.primaryContainer, cs.surface, cs.tertiaryContainer)))
            )
            BgMode.COLOR -> Box(Modifier.fillMaxSize().background(Color(ui.bgColor)))
            BgMode.IMAGE -> ImageBackground(ui)
            BgMode.GENERATED -> GeneratedBackground(
                ui.bgGen, ui.bgSeed,
                Modifier.fillMaxSize().then(if (ui.bgBlur > 0) Modifier.blur(ui.bgBlur.dp, BlurredEdgeTreatment.Rectangle) else Modifier)
            )
        }
        if (ui.bgMode == BgMode.IMAGE || ui.bgMode == BgMode.GENERATED) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f)))     // keeps the text readable
        }
    }
}

@Composable
private fun ImageBackground(ui: RingUi) {
    val bmp = remember(ui.bgImage) {
        runCatching { BitmapFactory.decodeFile(ui.bgImage)?.asImageBitmap() }.getOrNull()
    }
    if (bmp == null) {
        Box(Modifier.fillMaxSize().background(Color(0xFF14161A)))
    } else {
        Image(
            bitmap = bmp,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
                .then(if (ui.bgBlur > 0) Modifier.blur(ui.bgBlur.dp, BlurredEdgeTreatment.Rectangle) else Modifier)
        )
    }
}

/** Random artwork from the Material You palette (not AI): the same seed always draws the same picture. */
@Composable
fun GeneratedBackground(gen: BgGen, seed: Int, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val palette = listOf(cs.primary, cs.secondary, cs.tertiary, cs.primaryContainer, cs.secondaryContainer, cs.tertiaryContainer)
    val base = Brush.verticalGradient(listOf(cs.surfaceContainerHigh, cs.surface))
    Canvas(modifier.background(base)) {
        val rnd = kotlin.random.Random(seed)
        val w = size.width
        val h = size.height
        when (gen) {
            BgGen.BLOBS -> repeat(7) {
                val c = palette[rnd.nextInt(palette.size)]
                val r = (0.22f + rnd.nextFloat() * 0.4f) * max(w, h) * 0.7f
                val center = Offset(rnd.nextFloat() * w, rnd.nextFloat() * h)
                drawCircle(
                    brush = Brush.radialGradient(listOf(c.copy(alpha = 0.9f), c.copy(alpha = 0f)), center = center, radius = r),
                    radius = r,
                    center = center
                )
            }
            BgGen.SHAPES -> repeat(9) {
                val shape = BtnShape.entries[rnd.nextInt(BtnShape.entries.size)]
                val c = palette[rnd.nextInt(palette.size)]
                val r = min(w, h) * (0.12f + rnd.nextFloat() * 0.32f)
                val path = polarPath(shape.radius, rnd.nextFloat() * w, rnd.nextFloat() * h, r, rnd.nextFloat() * 360f)
                drawPath(path, c.copy(alpha = 0.38f))
            }
            BgGen.WAVES -> repeat(5) { i ->
                val c = palette[rnd.nextInt(palette.size)]
                val y0 = h * (0.15f + 0.17f * i + rnd.nextFloat() * 0.06f)
                val amp = h * (0.03f + rnd.nextFloat() * 0.05f)
                val freq = (1.2f + rnd.nextFloat() * 2.2f) * (2f * Math.PI.toFloat() / w)
                val phase = rnd.nextFloat() * 6.28f
                val path = androidx.compose.ui.graphics.Path()
                path.moveTo(0f, h)
                var x = 0f
                while (x <= w) {
                    path.lineTo(x, y0 + amp * kotlin.math.sin(x * freq + phase))
                    x += 8f
                }
                path.lineTo(w, h)
                path.close()
                drawPath(path, c.copy(alpha = 0.5f))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------- buttons

@Composable
private fun ButtonsRow(ui: RingUi, preview: Boolean, onAnswer: () -> Unit, onReject: () -> Unit, onBg: Color) {
    val cs = MaterialTheme.colorScheme
    val answerColor = if (ui.answerColor != 0) Color(ui.answerColor) else cs.primary
    val rejectColor = if (ui.rejectColor != 0) Color(ui.rejectColor) else cs.error
    val size = (if (preview) ui.btnSize * 0.7f else ui.btnSize.toFloat()).dp
    val arrangement = if (ui.spread) Arrangement.SpaceBetween else Arrangement.spacedBy(56.dp, Alignment.CenterHorizontally)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = if (ui.spread) 12.dp else 0.dp),
        horizontalArrangement = arrangement,
        verticalAlignment = Alignment.Bottom
    ) {
        CallButton(ui.rejectShape, rejectColor, size, ui.rejectAnim, Icons.Rounded.CallEnd, "Decline", ui.showLabels,
            ui.interaction == Interaction.SWIPE, preview, onBg, onReject)
        CallButton(ui.answerShape, answerColor, size, ui.answerAnim, Icons.Rounded.Call, "Answer", ui.showLabels,
            ui.interaction == Interaction.SWIPE, preview, onBg, onAnswer)
    }
}

@Composable
private fun CallButton(
    shape: BtnShape,
    color: Color,
    size: Dp,
    anim: BtnAnim,
    icon: ImageVector,
    label: String,
    showLabel: Boolean,
    swipe: Boolean,
    preview: Boolean,
    labelColor: Color,
    onTrigger: () -> Unit,
) {
    val inf = rememberInfiniteTransition(label = "callBtn")
    val shake by inf.animateFloat(
        initialValue = 0f, targetValue = 0f,
        animationSpec = infiniteRepeatable(
            keyframes {
                durationMillis = 1700
                0f at 0
                -14f at 120
                14f at 280
                -14f at 440
                14f at 600
                -8f at 760
                0f at 900
            },
            RepeatMode.Restart
        ),
        label = "shake"
    )
    val pulse by inf.animateFloat(1f, 1.14f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
    val bounce by inf.animateFloat(0f, -18f, infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "bounce")
    val ring by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Restart), label = "ring")

    val off = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val thresholdPx = with(LocalDensity.current) { 90.dp.toPx() }
    val trigger by rememberUpdatedState(onTrigger)
    val clipShape = remember(shape) { PolarShape(shape.radius) }
    val iconColor = if (color.luminance() > 0.55f) Color.Black else Color.White

    val input: Modifier = when {
        preview -> Modifier
        swipe -> Modifier.pointerInput(Unit) {
            detectVerticalDragGestures(
                onDragEnd = {
                    scope.launch {
                        if (off.value <= -thresholdPx) trigger() else off.animateTo(0f, spring())
                    }
                },
                onDragCancel = { scope.launch { off.animateTo(0f, spring()) } },
                onVerticalDrag = { change, dy ->
                    change.consume()
                    scope.launch { off.snapTo((off.value + dy).coerceIn(-thresholdPx * 1.4f, 0f)) }
                }
            )
        }
        else -> Modifier.clickable { trigger() }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size + 32.dp), contentAlignment = Alignment.Center) {
            if (anim == BtnAnim.RIPPLE) {
                Box(
                    Modifier
                        .size(size)
                        .graphicsLayer {
                            scaleX = 1f + ring * 0.7f
                            scaleY = 1f + ring * 0.7f
                            alpha = (1f - ring) * 0.55f
                        }
                        .clip(clipShape)
                        .background(color)
                )
            }
            Box(
                Modifier
                    .size(size)
                    .graphicsLayer {
                        translationY = off.value + (if (anim == BtnAnim.BOUNCE) bounce else 0f)
                        rotationZ = if (anim == BtnAnim.SHAKE) shake else 0f
                        val s = if (anim == BtnAnim.PULSE) pulse else 1f
                        scaleX = s
                        scaleY = s
                    }
                    .clip(clipShape)
                    .background(color)
                    .then(input),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, label, Modifier.size(size * 0.45f), tint = iconColor)
            }
        }
        if (showLabel) {
            Text(
                if (swipe) "$label ↑" else label,
                style = MaterialTheme.typography.labelMedium,
                color = labelColor.copy(alpha = 0.85f)
            )
        }
    }
}
