package com.autoanswer.recorder

import androidx.compose.ui.geometry.Offset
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
import kotlin.math.pow
import kotlin.math.sin

// ---------------------------------------------------------------------------------------------------- shapes
// Every shape is a list of points around (0, 0) that fills the box -1..1. Corners are rounded with real curves
// (quadratic Beziers) so triangles, pentagons and stars come out soft, not sharp.

private fun polarPoints(fn: (Double) -> Double, steps: Int = 180): List<Offset> =
    (0 until steps).map { i ->
        val t = 2 * PI * i / steps
        val r = fn(t)
        Offset((r * sin(t)).toFloat(), (-r * cos(t)).toFloat())
    }

/** Regular polygon, first corner pointing up, rotated by [rotDeg]. */
private fun ngon(n: Int, rotDeg: Double = 0.0): List<Offset> =
    (0 until n).map { k ->
        val a = (rotDeg + 360.0 * k / n) * PI / 180.0
        Offset(sin(a).toFloat(), -cos(a).toFloat())
    }

/** Star with [n] points; [inner] is the radius of the notches. */
private fun starPoints(n: Int, inner: Float): List<Offset> =
    (0 until 2 * n).map { k ->
        val a = PI * k / n
        val r = if (k % 2 == 0) 1f else inner
        Offset((r * sin(a)).toFloat(), (-r * cos(a)).toFloat())
    }

/**
 * Rounds every corner of a polygon: the curve starts [roundness] (0..0.5) of the shorter adjacent edge away from the
 * corner on both sides and bends towards the corner. 0.5 = the curve reaches the middle of the edges (very soft).
 */
private fun roundedPolygon(vertices: List<Offset>, roundness: Float, samples: Int = 16): List<Offset> {
    val out = ArrayList<Offset>()
    val n = vertices.size
    for (i in 0 until n) {
        val prev = vertices[(i + n - 1) % n]
        val cur = vertices[i]
        val next = vertices[(i + 1) % n]
        val d1 = (prev - cur).getDistance()
        val d2 = (next - cur).getDistance()
        val rad = roundness * minOf(d1, d2)
        val a = cur + (prev - cur) * (rad / d1)
        val b = cur + (next - cur) * (rad / d2)
        for (k in 0..samples) {
            val t = k / samples.toFloat()
            val u = 1f - t
            out.add(
                Offset(
                    u * u * a.x + 2f * u * t * cur.x + t * t * b.x,
                    u * u * a.y + 2f * u * t * cur.y + t * t * b.y
                )
            )
        }
    }
    return out
}

/** Smooth lobes ("cookie", "flower", "burst", "clover"): [n] lobes of depth [a]. */
private fun lobePoints(n: Int, a: Double): List<Offset> = polarPoints({ t -> (1.0 + a * cos(n * t)) / (1.0 + a) })

private fun squirclePoints(): List<Offset> =
    polarPoints({ t -> 1.0 / (abs(cos(t)).pow(4.0) + abs(sin(t)).pow(4.0)).pow(0.25) })

/** Scales and centres the points so the shape touches the -1..1 box on its longer side. */
private fun fitUnit(pts: List<Offset>): List<Offset> {
    var minX = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE
    var minY = Float.MAX_VALUE
    var maxY = -Float.MAX_VALUE
    for (p in pts) {
        if (p.x < minX) minX = p.x
        if (p.x > maxX) maxX = p.x
        if (p.y < minY) minY = p.y
        if (p.y > maxY) maxY = p.y
    }
    val cx = (minX + maxX) / 2f
    val cy = (minY + maxY) / 2f
    val size = maxOf(maxX - minX, maxY - minY).coerceAtLeast(0.0001f)
    val k = 2f / size
    return pts.map { Offset((it.x - cx) * k, (it.y - cy) * k) }
}

enum class BtnShape(val title: String, private val make: () -> List<Offset>) {
    CIRCLE("Circle", { polarPoints({ 1.0 }) }),
    SQUIRCLE("Squircle", { squirclePoints() }),
    SQUARE("Rounded square", { roundedPolygon(ngon(4, 45.0), 0.42f) }),
    TRIANGLE("Triangle", { roundedPolygon(ngon(3), 0.45f) }),
    PENTAGON("Pentagon", { roundedPolygon(ngon(5), 0.45f) }),
    HEXAGON("Hexagon", { roundedPolygon(ngon(6), 0.45f) }),
    DIAMOND("Diamond", { roundedPolygon(ngon(4), 0.45f) }),
    STAR("Star", { roundedPolygon(starPoints(5, 0.55f), 0.45f) }),
    BURST("Burst", { lobePoints(12, 0.09) }),
    SUNNY("Sunny", { lobePoints(8, 0.14) }),
    COOKIE("Cookie", { lobePoints(9, 0.07) }),
    CLOVER("Clover", { lobePoints(4, 0.3) }),
    FLOWER("Flower", { lobePoints(6, 0.22) });

    private val unit: List<Offset> by lazy { fitUnit(make()) }

    /** The outline as a path centred on ([cx], [cy]) with half-size [r], optionally rotated by [rotDeg]. */
    fun path(cx: Float, cy: Float, r: Float, rotDeg: Float = 0f): Path {
        val rad = rotDeg * PI / 180.0
        val cr = cos(rad).toFloat()
        val sr = sin(rad).toFloat()
        val path = Path()
        unit.forEachIndexed { i, p ->
            val x = cx + r * (p.x * cr - p.y * sr)
            val y = cy + r * (p.x * sr + p.y * cr)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }
}

class PolarShape(private val shape: BtnShape) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = minOf(size.width, size.height) / 2f
        return Outline.Generic(shape.path(size.width / 2f, size.height / 2f, r))
    }
}

// ---------------------------------------------------------------------------------------------------- options

enum class BtnAnim(val title: String) { NONE("None"), SHAKE("Shake"), PULSE("Pulse"), RIPPLE("Ripple"), BOUNCE("Bounce") }
enum class Interaction(val title: String) { TAP("Tap"), SWIPE("Swipe up") }
enum class NameStyle(val title: String) { PLAIN("Plain"), GRADIENT("Gradient") }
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
    val answerIconColor: Int = 0,      // 0 = automatic (black or white, whichever reads better)
    val rejectIconColor: Int = 0,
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
        answerIconColor = 0, rejectIconColor = 0,
        interaction = Interaction.TAP, answerAnim = BtnAnim.SHAKE, rejectAnim = BtnAnim.NONE,
        spread = false, showLabels = false, showAvatar = true
    )
    RingPreset.ONEUI -> copy(
        preset = p, bgMode = BgMode.COLOR, bgColor = 0xFF101216.toInt(), nameStyle = NameStyle.PLAIN, nameColor = 0,
        answerShape = BtnShape.CIRCLE, rejectShape = BtnShape.CIRCLE,
        answerColor = 0xFF2BB673.toInt(), rejectColor = 0xFFE5484D.toInt(), btnSize = 76,
        answerIconColor = 0, rejectIconColor = 0,
        interaction = Interaction.TAP, answerAnim = BtnAnim.PULSE, rejectAnim = BtnAnim.NONE,
        spread = true, showLabels = true, showAvatar = true
    )
    RingPreset.HYPEROS -> copy(
        preset = p, bgMode = BgMode.GENERATED, bgGen = BgGen.BLOBS, nameStyle = NameStyle.PLAIN, nameColor = 0,
        answerShape = BtnShape.CIRCLE, rejectShape = BtnShape.CIRCLE,
        answerColor = 0xFF1FC45A.toInt(), rejectColor = 0xFFFF3B30.toInt(), btnSize = 80,
        answerIconColor = 0, rejectIconColor = 0,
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
        .put("answerIconColor", u.answerIconColor).put("rejectIconColor", u.rejectIconColor)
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
            answerIconColor = o.optInt("answerIconColor", d.answerIconColor),
            rejectIconColor = o.optInt("rejectIconColor", d.rejectIconColor),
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
