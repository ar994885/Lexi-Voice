package com.example.data.prefs

import org.json.JSONObject

enum class ReaderAnnotationStyle(val label: String) {
    FILL("Fill"), UNDERLINE("Underline"), STRIKE("Strike"), WAVY("Wavy");
    companion object {
        fun fromStored(value: String?): ReaderAnnotationStyle =
            entries.firstOrNull { it.name.equals(value, true) } ?: FILL
    }
}
enum class ReaderLookup(val label: String) {
    WEB("Web definition"), DEVICE("Installed lookup apps")
}
enum class ReaderRulerStyle(val label: String) {
    BAND("Reading band"), UNDERLINE("Underline")
}

/** Global reading aids; autoscroll activation itself is intentionally session-only. */
data class ReaderFocusOptions(
    val bionic: Boolean = false,
    val firstWord: Boolean = false,
    val scrollSpeed: Int = 4,
    val annotationStyle: ReaderAnnotationStyle = ReaderAnnotationStyle.FILL,
    val annotationColor: String = "#FFEB3B",
    val lookup: ReaderLookup = ReaderLookup.WEB,
    val ruler: Boolean = false,
    val rulerStyle: ReaderRulerStyle = ReaderRulerStyle.BAND,
    val rulerHeight: Int = 64,
    val rulerOpacity: Int = 35,
    val rulerPosition: Float = .45f
) {
    private fun finitePosition() = if (rulerPosition.isFinite()) rulerPosition.coerceIn(.05f,.95f) else .45f
    fun encode(): String = JSONObject().put("bionic",bionic).put("firstWord",firstWord)
        .put("speed",scrollSpeed.coerceIn(1,10)).put("annotationStyle",annotationStyle.name)
        .put("annotationColor",readerColorHex(annotationColor) ?: "#FFEB3B").put("lookup",lookup.name)
        .put("ruler",ruler).put("rulerStyle",rulerStyle.name).put("rulerHeight",rulerHeight.coerceIn(28,130))
        .put("rulerOpacity",rulerOpacity.coerceIn(8,80)).put("rulerPosition",finitePosition().toDouble()).toString()
    /** Only these fields modify the rendered document. */
    fun documentOnly() = ReaderFocusOptions(bionic=bionic,firstWord=firstWord)
    companion object {
        fun decode(raw: String?): ReaderFocusOptions = runCatching {
            val j=JSONObject(raw ?: "{}")
            val position=j.optDouble("rulerPosition",.45).toFloat().let { if(it.isFinite()) it.coerceIn(.05f,.95f) else .45f }
            ReaderFocusOptions(j.optBoolean("bionic"), j.optBoolean("firstWord"), j.optInt("speed",4).coerceIn(1,10),
                ReaderAnnotationStyle.fromStored(j.optString("annotationStyle")), readerColorHex(j.optString("annotationColor")) ?: "#FFEB3B",
                runCatching{ReaderLookup.valueOf(j.optString("lookup"))}.getOrDefault(ReaderLookup.WEB),
                j.optBoolean("ruler"),runCatching{ReaderRulerStyle.valueOf(j.optString("rulerStyle"))}.getOrDefault(ReaderRulerStyle.BAND),
                j.optInt("rulerHeight",64).coerceIn(28,130),j.optInt("rulerOpacity",35).coerceIn(8,80),position)
        }.getOrDefault(ReaderFocusOptions())
    }
}

/** Frame-paced scroll distance, preserves fractional pixels; no jump after a long stall. */
internal class ReaderAutoScrollIntegrator(speed: Int, density: Float) {
    private val pixelsPerSecond = (8f*speed.coerceIn(1,10))*(density.takeIf{it.isFinite() && it>0f} ?: 1f).coerceIn(.5f,5f)
    private var previous: Long? = null
    private var remainder = 0.0
    fun frame(timeNanos: Long): Int {
        val prior=previous
        previous=timeNanos
        if(prior==null || timeNanos<=prior) return 0
        val delta=(timeNanos-prior).coerceAtMost(50_000_000L)
        val distance = remainder + (delta/1_000_000_000.0)*pixelsPerSecond
        val step = distance.toInt()
        remainder = distance-step
        return step
    }
}
