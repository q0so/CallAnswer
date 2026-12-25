package com.autoanswer.recorder

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

// ---------------------------------------------------------------------------------------------------- shapes
// Every shape is a polar function radius(angle) in 0..1.2 (angle 0 = pointing up, clockwise), drawn as a smooth path.

/** Regular polygon with [n] corners, corners softened by [soft] (0 = sharp, 1 = circle). [rot] rotates it (radians). */
private fun poly(n: Int, soft: Double, rot: Double = 0.0): (Double) -> Double = { t0 ->
    val seg = 2 * PI / n
    val t = (((t0 + rot) % seg) + seg) % seg
    val r = cos(PI / n) / cos(t - PI / n)
    r + (1.0 - r) * soft
}

/** Smooth lobes ("cookie", "flower", "burst", "clover"): [n] lobes of depth [a]. */
private fun lobes(n: Int, a: Double): (Double) -> Double = { t -> (1.0 + a * cos(n * t)) / (1.0 + a) }

/** Star with [n] points; [inner] is the radius of the notches. */
private fun star(n: Int, inner: Double): (Double) -> Double = { t0 ->
    val half = PI / n
    val tt = ((t0 % (2 * PI)) + 2 * PI) % (2 * PI)
    val k = tt / half
    val idx = floor(k).toInt()
    val f = k - idx
    val a = if (idx % 2 == 0) 1.0 else inner
    val b = if (idx % 2 == 0) inner else 1.0
    a + (b - a) * f
}

private fun squircle(): (Double) -> Double = { t ->
    1.0 / (abs(cos(t)).pow(4.0) + abs(sin(t)).pow(4.0)).pow(0.25) / 1.07
}

enum class BtnShape(val title: String, val radius: (Double) -> Double) {
    CIRCLE("Circle", { 1.0 }),
    SQUIRCLE("Squircle", squircle()),
    SQUARE("Rounded square", poly(4, 0.4, -PI / 4)),
    TRIANGLE("Triangle", poly(3, 0.45)),
    PENTAGON("Pentagon", poly(5, 0.3)),
    HEXAGON("Hexagon", poly(6, 0.25)),
    DIAMOND("Diamond", poly(4, 0.3)),
    STAR("Star", star(5, 0.55)),
    BURST("Burst", lobes(12, 0.09)),
    SUNNY("Sunny", lobes(8, 0.14)),
    COOKIE("Cookie", lobes(9, 0.07)),
    CLOVER("Clover", lobes(4, 0.3)),
    FLOWER("Flower", lobes(6, 0.22)),
}

fun polarPath(radius: (Double) -> Double, cx: Float, cy: Float, r: Float, rotationDeg: Float = 0f, steps: Int = 180): Path {
    val path = Path()
    val rot = rotationDeg * PI / 180.0
    for (i in 0..steps) {
        val t = 2 * PI * i / steps
        val rr = r * radius(t)
        val x = cx + (rr * sin(t + rot)).toFloat()
        val y = cy - (rr * cos(t + rot)).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

class PolarShape(private val radius: (Double) -> Double) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = minOf(size.width, size.height) / 2f
        return Outline.Generic(polarPath(radius, size.width / 2f, size.height / 2f, r))
    }
}

// ---------------------------------------------------------------------------------------------------- options

enum class BtnAnim(val title: String) { NONE("None"), SHAKE("Shake"), PULSE("Pulse"), RIPPLE("Ripple"), BOUNCE("Bounce") }
enum class Interaction(val title: String) { TAP("Tap"), SWIPE("Swipe up") }
enum class NameStyle(val title: String) { PLAIN("Plain"), GLASS("Liquid glass"), GRADIENT("Gradient") }
enum class BgMode(val title: String) { DYNAMIC("Material You"), COLOR("Color"), IMAGE("Image"), GENERATED("Generated") }
enum class BgGen(val title: String) { BLOBS("Blobs"), SHAPES("Shapes"), WAVES("Waves") }
enum class RingPreset(val title: String) { M3("Material You"), ONEUI("One UI style"), HYPEROS("HyperOS style") }

enum class OwnerTone(val title: String) {
    PHONE("Phone ringtone"),
    OWN("A tone from the list"),
    SAME("Same tone as the caller hears"),
}

enum class RingEnd(val title: String) {
    HANG_UP("Hang up"),
    AUTO_REPLY("Auto-reply (play the greeting)"),
}

/** Everything about how the fake incoming-call screen looks and behaves. A colour of 0 means "from the theme". */
data class RingUi(
    val preset: RingPreset = RingPreset.M3,
    val nameColor: Int = 0,
    val nameStyle: NameStyle = NameStyle.PLAIN,
    val fontPath: String? = null,
    val fontName: String = "",
    val bgMode: BgMode = BgMode.DYNAMIC,
    val bgColor: Int = 0xFF14161A.toInt(),
    val bgImage: String? = null,
    val bgGen: BgGen = BgGen.BLOBS,
    val bgSeed: Int = 7,
    val bgBlur: Int = 0,
    val answerShape: BtnShape = BtnShape.CIRCLE,
    val rejectShape: BtnShape = BtnShape.CIRCLE,
    val answerColor: Int = 0,
    val rejectColor: Int = 0,
    val btnSize: Int = 84,
    val interaction: Interaction = Interaction.TAP,
    val answerAnim: BtnAnim = BtnAnim.SHAKE,
    val rejectAnim: BtnAnim = BtnAnim.NONE,
    val spread: Boolean = false,
    val showLabels: Boolean = false,
    val showAvatar: Boolean = true,
)

/** Starting points that imitate the look of other phone makers. Content choices (font, image, seed) are kept. */
fun RingUi.withPreset(p: RingPreset): RingUi = when (p) {
    RingPreset.M3 -> copy(
        preset = p, bgMode = BgMode.DYNAMIC, nameStyle = NameStyle.PLAIN, nameColor = 0,
        answerShape = BtnShape.CIRCLE, rejectShape = BtnShape.CIRCLE, answerColor = 0, rejectColor = 0, btnSize = 84,
        interaction = Interaction.TAP, answerAnim = BtnAnim.SHAKE, rejectAnim = BtnAnim.NONE,
        spread = false, showLabels = false, showAvatar = true
    )
    RingPreset.ONEUI -> copy(
        preset = p, bgMode = BgMode.COLOR, bgColor = 0xFF101216.toInt(), nameStyle = NameStyle.PLAIN, nameColor = 0,
        answerShape = BtnShape.CIRCLE, rejectShape = BtnShape.CIRCLE,
        answerColor = 0xFF2BB673.toInt(), rejectColor = 0xFFE5484D.toInt(), btnSize = 76,
        interaction = Interaction.TAP, answerAnim = BtnAnim.PULSE, rejectAnim = BtnAnim.NONE,
        spread = true, showLabels = true, showAvatar = true
    )
    RingPreset.HYPEROS -> copy(
        preset = p, bgMode = BgMode.GENERATED, bgGen = BgGen.BLOBS, nameStyle = NameStyle.GLASS, nameColor = 0,
        answerShape = BtnShape.CIRCLE, rejectShape = BtnShape.CIRCLE,
        answerColor = 0xFF1FC45A.toInt(), rejectColor = 0xFFFF3B30.toInt(), btnSize = 80,
        interaction = Interaction.SWIPE, answerAnim = BtnAnim.BOUNCE, rejectAnim = BtnAnim.NONE,
        spread = false, showLabels = true, showAvatar = true
    )
}

// ---------------------------------------------------------------------------------------------------- json

private inline fun <reified T : Enum<T>> JSONObject.enumOr(key: String, def: T): T =
    runCatching { enumValueOf<T>(optString(key, def.name)) }.getOrDefault(def)

fun ringUiToJson(u: RingUi): String {
    val o = JSONObject()
        .put("preset", u.preset.name)
        .put("nameColor", u.nameColor).put("nameStyle", u.nameStyle.name)
        .put("fontName", u.fontName)
        .put("bgMode", u.bgMode.name).put("bgColor", u.bgColor)
        .put("bgGen", u.bgGen.name).put("bgSeed", u.bgSeed).put("bgBlur", u.bgBlur)
        .put("answerShape", u.answerShape.name).put("rejectShape", u.rejectShape.name)
        .put("answerColor", u.answerColor).put("rejectColor", u.rejectColor).put("btnSize", u.btnSize)
        .put("interaction", u.interaction.name)
        .put("answerAnim", u.answerAnim.name).put("rejectAnim", u.rejectAnim.name)
        .put("spread", u.spread).put("showLabels", u.showLabels).put("showAvatar", u.showAvatar)
    if (u.fontPath != null) o.put("fontPath", u.fontPath)
    if (u.bgImage != null) o.put("bgImage", u.bgImage)
    return o.toString()
}

fun ringUiFromJson(s: String?): RingUi {
    if (s.isNullOrBlank()) return RingUi()
    return try {
        val o = JSONObject(s)
        val d = RingUi()
        RingUi(
            preset = o.enumOr("preset", d.preset),
            nameColor = o.optInt("nameColor", d.nameColor),
            nameStyle = o.enumOr("nameStyle", d.nameStyle),
            fontPath = if (o.has("fontPath")) o.optString("fontPath") else null,
            fontName = o.optString("fontName", ""),
            bgMode = o.enumOr("bgMode", d.bgMode),
            bgColor = o.optInt("bgColor", d.bgColor),
            bgImage = if (o.has("bgImage")) o.optString("bgImage") else null,
            bgGen = o.enumOr("bgGen", d.bgGen),
            bgSeed = o.optInt("bgSeed", d.bgSeed),
            bgBlur = o.optInt("bgBlur", d.bgBlur),
            answerShape = o.enumOr("answerShape", d.answerShape),
            rejectShape = o.enumOr("rejectShape", d.rejectShape),
            answerColor = o.optInt("answerColor", d.answerColor),
            rejectColor = o.optInt("rejectColor", d.rejectColor),
            btnSize = o.optInt("btnSize", d.btnSize).coerceIn(56, 120),
            interaction = o.enumOr("interaction", d.interaction),
            answerAnim = o.enumOr("answerAnim", d.answerAnim),
            rejectAnim = o.enumOr("rejectAnim", d.rejectAnim),
            spread = o.optBoolean("spread", d.spread),
            showLabels = o.optBoolean("showLabels", d.showLabels),
            showAvatar = o.optBoolean("showAvatar", d.showAvatar),
        )
    } catch (_: Throwable) {
        RingUi()
    }
}
