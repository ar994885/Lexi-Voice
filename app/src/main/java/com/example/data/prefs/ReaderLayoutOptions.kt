package com.example.data.prefs

import org.json.JSONObject
import kotlin.math.roundToInt

/** Opt-in layout overrides. The zero/legacy state retains existing Scroll and Paged geometry. */
data class ReaderLayoutOptions(
    val fontScale: Float = 1f,
    val scaleMargins: Boolean = false,
    val independentMargins: Boolean = false,
    val left: Int = 20,
    val right: Int = 20,
    val top: Int = 14,
    val bottom: Int = 14,
    val wideSpread: Boolean = false,
    val condense: Int = CONDENSE_NEUTRAL,
    val optimizeText: Boolean = false
) {
    fun scale() = if (fontScale.isFinite()) fontScale.coerceIn(.7f,1.8f) else 1f
    fun effectiveFont(base: Float, usePublisherTypography: Boolean): Int =
        (base.toInt().coerceIn(12,36) * if(usePublisherTypography) 1f else scale()).roundToInt().coerceIn(8,65)

    fun margins(base: Int, paged: Boolean): ReaderMargins {
        val factor = if (scaleMargins) scale() else 1f
        fun side(v: Int) = (v * factor).roundToInt().coerceIn(0,64)
        fun vertical(v: Int) = (v * factor).roundToInt().coerceIn(0,96)
        val regular = base.coerceIn(8,48)
        return ReaderMargins(
            side(if(independentMargins)left.coerceIn(0,64) else regular),
            side(if(independentMargins)right.coerceIn(0,64) else regular),
            vertical(if(independentMargins)top.coerceIn(0,80) else if(paged)14 else 18),
            vertical(if(independentMargins)bottom.coerceIn(0,80) else if(paged)14 else 64)
        )
    }

    fun encode() = JSONObject().put("scale",scale().toDouble()).put("scaleMargins",scaleMargins)
        .put("independentMargins",independentMargins).put("left",left.coerceIn(0,64)).put("right",right.coerceIn(0,64))
        .put("top",top.coerceIn(0,80)).put("bottom",bottom.coerceIn(0,80)).put("wideSpread",wideSpread)
        .put("condenseVersion",CONDENSE_VERSION)
        .put("condense",condense.coerceIn(CONDENSE_MIN,CONDENSE_MAX)).put("optimizeText",optimizeText).toString()

    companion object {
        const val CONDENSE_VERSION = 2
        const val CONDENSE_MIN = 75
        const val CONDENSE_NEUTRAL = 100
        const val CONDENSE_MAX = 125

        fun decode(raw: String?): ReaderLayoutOptions = runCatching {
            val j=JSONObject(raw ?: "{}")
            val version = j.optInt("condenseVersion", 1)
            val migratedCondense = if (version >= CONDENSE_VERSION) {
                j.optInt("condense", CONDENSE_NEUTRAL).coerceIn(CONDENSE_MIN, CONDENSE_MAX)
            } else {
                // Legacy v1 stored a 0..15% letter-spacing tracking offset, not glyph width.
                // Migrate neutrally to 100% rather than inventing a false width equivalence.
                CONDENSE_NEUTRAL
            }
            ReaderLayoutOptions(j.optDouble("scale",1.0).toFloat().let{if(it.isFinite())it.coerceIn(.7f,1.8f) else 1f},
                j.optBoolean("scaleMargins"),j.optBoolean("independentMargins"),j.optInt("left",20).coerceIn(0,64),
                j.optInt("right",20).coerceIn(0,64),j.optInt("top",14).coerceIn(0,80),j.optInt("bottom",14).coerceIn(0,80),
                j.optBoolean("wideSpread"),migratedCondense,j.optBoolean("optimizeText"))
        }.getOrDefault(ReaderLayoutOptions())
    }
}

data class ReaderMargins(val left:Int,val right:Int,val top:Int,val bottom:Int) {
    val horizontal get()=left+right
    val vertical get()=top+bottom
}

/** Body font remains the existing selection. These optional semantic roles override only their blocks. */
data class ReaderRoleFont(val family: ReaderFontFamily=ReaderFontFamily.ORIGINAL,val customName:String="") {
    private fun safeName()=customName.takeIf { it.length in 1..128 && it.none { c -> c.isISOControl() || c=='/' || c=='\\' } }.orEmpty()
    fun encode()=JSONObject().put("family",family.name).put("name",safeName())
    fun safeCustomName()=if(family==ReaderFontFamily.CUSTOM)safeName() else ""
    fun cssStack(alias:String):String?=when(family){
        ReaderFontFamily.ORIGINAL -> null
        ReaderFontFamily.SERIF -> "LexiLiterata, Georgia, serif"
        ReaderFontFamily.SANS_SERIF -> "LexiSans, sans-serif"
        ReaderFontFamily.MONOSPACE -> "LexiMono, monospace"
        ReaderFontFamily.DYSLEXIA -> "LexiDyslexia, LexiSans, sans-serif"
        ReaderFontFamily.CUSTOM -> if(safeCustomName().isNotBlank()) "'$alias', sans-serif" else null
    }
    fun resolve(installed:Set<String>)=if(family==ReaderFontFamily.CUSTOM && safeCustomName() !in installed)ReaderRoleFont() else this
    companion object {
        fun decode(j:JSONObject?)=ReaderRoleFont(
            ReaderFontFamily.entries.firstOrNull{it.name==j?.optString("family")} ?: ReaderFontFamily.ORIGINAL,
            j?.optString("name").orEmpty().take(128)).let {
                if(it.family==ReaderFontFamily.CUSTOM && it.safeCustomName().isBlank()) ReaderRoleFont() else it
            }
    }
}

data class ReaderRoleFonts(
    val heading:ReaderRoleFont=ReaderRoleFont(),
    val quote:ReaderRoleFont=ReaderRoleFont(),
    val code:ReaderRoleFont=ReaderRoleFont()
) {
    fun entries()=listOf("LexiRoleHeading" to heading,"LexiRoleQuote" to quote,"LexiRoleCode" to code)
    fun encode()=JSONObject().put("heading",heading.encode()).put("quote",quote.encode()).put("code",code.encode()).toString()
    fun resolve(installed:Set<String>)=copy(heading=heading.resolve(installed),quote=quote.resolve(installed),code=code.resolve(installed))
    fun withoutDeleted(name:String)=copy(
        heading=if(heading.safeCustomName()==name)ReaderRoleFont() else heading,
        quote=if(quote.safeCustomName()==name)ReaderRoleFont() else quote,
        code=if(code.safeCustomName()==name)ReaderRoleFont() else code)
    fun css(
        includeHeading: Boolean = true,
        includeQuote: Boolean = true,
        includeCode: Boolean = true
    ):String=buildString {
        fun rule(role:ReaderRoleFont,alias:String,tags:List<String>){
            val stack=role.cssStack(alias) ?: return
            // Override actual text descendants too, because the existing body-font control
            // explicitly sets span families. Preserve ruby annotations and embedded SVG.
            val selectors=tags.flatMap{ tag -> listOf("body $tag","body $tag :is(span,em,strong,i,b,small,a,sup,sub)") }
            append(selectors.joinToString(",")).append("{font-family:").append(stack).append(" !important;}")
        }
        if (includeQuote) rule(quote,"LexiRoleQuote",listOf("blockquote"))
        if (includeHeading) rule(heading,"LexiRoleHeading",listOf("h1","h2","h3","h4","h5","h6"))
        if (includeCode) rule(code,"LexiRoleCode",listOf("pre","code","kbd","samp"))
    }
    companion object {
        fun decode(raw:String?):ReaderRoleFonts=runCatching{
            val j=JSONObject(raw ?: "{}")
            ReaderRoleFonts(ReaderRoleFont.decode(j.optJSONObject("heading")),ReaderRoleFont.decode(j.optJSONObject("quote")),
                ReaderRoleFont.decode(j.optJSONObject("code")))
        }.getOrDefault(ReaderRoleFonts())
    }
}
