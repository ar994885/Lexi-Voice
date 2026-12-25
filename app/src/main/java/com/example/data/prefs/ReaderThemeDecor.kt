package com.example.data.prefs

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.pow

/** Only validated opaque RGB colors enter the reader CSS. */
internal fun readerBackgroundId(raw: String): String? = raw.takeIf { it.matches(Regex("[a-f0-9]{32}")) }
internal fun readerBackgroundFileName(raw: String, selectedId: String): String? {
    val token = readerBackgroundId(selectedId) ?: return null
    return raw.takeIf { it.matches(Regex("${token}-[0-3]\\.webp")) }
}

internal fun readerColorHex(raw: String): String? =
    raw.trim().takeIf { it.matches(Regex("#[0-9a-fA-F]{6}")) }?.uppercase(Locale.US)

internal fun readerContrastRatio(a: String, b: String): Double? {
    fun luminance(raw: String): Double? {
        val hex = readerColorHex(raw) ?: return null
        val rgb = hex.substring(1).toInt(16)
        fun linear(v: Int): Double {
            val c = v / 255.0
            return if (c <= .04045) c / 12.92 else ((c + .055) / 1.055).pow(2.4)
        }
        return .2126 * linear(rgb shr 16 and 255) + .7152 * linear(rgb shr 8 and 255) + .0722 * linear(rgb and 255)
    }
    val first = luminance(a) ?: return null
    val second = luminance(b) ?: return null
    return (maxOf(first,second)+.05)/(minOf(first,second)+.05)
}

enum class ReaderPaperTexture(val label: String) {
    NONE("None"), PAPER("Paper"), LINEN("Linen"), STARS("Starry"), PARCHMENT("Parchment"), MIST("Slate mist"), CUSTOM("Custom image")
}

data class ReaderSavedPalette(val name: String, val background: String, val text: String,
    val link: String, val footer: String = "") {
    internal fun validated(): ReaderSavedPalette? {
        val title = name.trim().take(48)
        return ReaderSavedPalette(title, readerColorHex(background) ?: return null,
            readerColorHex(text) ?: return null, readerColorHex(link) ?: return null,
            readerColorHex(footer).orEmpty()).takeIf { title.isNotBlank() }
    }
}
data class ReaderThemeDecor(
    val overridePublisherColors: Boolean = false,
    val footerHex: String = "",
    val warmth: Int = 0,
    val dimmer: Int = 0,
    val texture: ReaderPaperTexture = ReaderPaperTexture.NONE,
    val textureOpacity: Int = 30,
    val invertImagesInDark: Boolean = false,
    val transparentImages: Boolean = false,
    val savedPalettes: List<ReaderSavedPalette> = emptyList(),
    val customBackgroundId: String = "",
    val backgroundBlur: Int = 0,
    val lastDayTheme: String = "WARM_SEPIA",
    val lastNightTheme: String = "DARK_SLATE",
    val applyBackgroundToLibrary: Boolean = false
) {
    fun encode(): String {
        val list = JSONArray()
        savedPalettes.mapNotNull(ReaderSavedPalette::validated).distinctBy { it.name.lowercase(Locale.ROOT) }
            .take(24).forEach { p ->
                list.put(JSONObject().put("name",p.name).put("background",p.background).put("text",p.text)
                    .put("link",p.link).put("footer",p.footer))
            }
        return JSONObject().put("override",overridePublisherColors).put("footer",readerColorHex(footerHex).orEmpty())
            .put("warmth",warmth.coerceIn(0,60)).put("dimmer",dimmer.coerceIn(0,70)).put("texture",texture.name)
            .put("opacity",textureOpacity.coerceIn(0,100)).put("invert",invertImagesInDark)
            .put("transparent",transparentImages).put("palettes",list)
            .put("backgroundId",readerBackgroundId(customBackgroundId).orEmpty()).put("blur",backgroundBlur.coerceIn(0,3))
            .put("lastDayTheme",lastDayTheme.take(32)).put("lastNightTheme",lastNightTheme.take(32))
            .put("libraryBackground",applyBackgroundToLibrary).toString()
    }
    /** A subtle, CSS-only paper treatment, shared by the live document and its turn layers.
     * No image allocation, DOM nodes, timers or per-word modifications. */
    internal fun textureCss(dark: Boolean, bgHex: String = "#FFFFFF", backgroundPrefix: String? = null): String {
        if (texture == ReaderPaperTexture.NONE || textureOpacity <= 0) return ""
        // User's image and fade: the URL is assembled solely from a validated random
        // ID and bounded level. The native layer serves only that selected token.
        val selected = readerBackgroundId(customBackgroundId)
        if (texture == ReaderPaperTexture.CUSTOM) {
            if (selected == null || backgroundPrefix == null) return ""
            val rgb = (readerColorHex(bgHex) ?: "#FFFFFF").drop(1).toInt(16)
            val shade = "${rgb shr 16 and 255},${rgb shr 8 and 255},${rgb and 255}"
            val alpha = String.format(Locale.US,"%.3f",1f-textureOpacity.coerceIn(0,100)/100f)
            val url = "$backgroundPrefix$selected-${backgroundBlur.coerceIn(0,3)}.webp"
            return "html, #lexi-turn-stage [data-lexi-layer=front], #lexi-turn-stage [data-lexi-layer=reveal] {background-image:linear-gradient(rgba($shade,$alpha),rgba($shade,$alpha)),url('$url') !important;background-size:100vw 100vh,auto 100vh !important;background-position:center top !important;background-repeat:repeat-y!important;} html>body,#lexi-turn-stage .lexi-clone {background-color:transparent!important;}"
        }
        val tone = if (dark) "255,255,255" else "0,0,0"
        val opacity = String.format(Locale.US,"%.3f",textureOpacity.coerceIn(0,100)/100f*.22f)
        val rgba = "rgba($tone,$opacity)"
        val pattern=when(texture){
            ReaderPaperTexture.NONE, ReaderPaperTexture.CUSTOM -> return ""
            ReaderPaperTexture.PAPER -> "radial-gradient(circle at 25% 25%, $rgba 0.5px, transparent 1px)"
            ReaderPaperTexture.LINEN -> "repeating-linear-gradient(0deg, $rgba 0px, transparent 1px, transparent 4px), repeating-linear-gradient(90deg, $rgba 0px, transparent 1px, transparent 4px)"
            ReaderPaperTexture.STARS -> "radial-gradient(circle at 9px 17px, $rgba 1px, transparent 1.5px), radial-gradient(circle at 43px 57px, $rgba 0.7px, transparent 1px)"
            ReaderPaperTexture.PARCHMENT -> "radial-gradient(ellipse at 30% 40%, $rgba 1px,transparent 3px),radial-gradient(ellipse at 73% 83%, $rgba .7px,transparent 2px)"
            ReaderPaperTexture.MIST -> "radial-gradient(ellipse at 20% 15%, $rgba,transparent 58%),radial-gradient(ellipse at 80% 90%, $rgba,transparent 65%)"
        }
        val size=when(texture){ReaderPaperTexture.PAPER->"7px 7px"; ReaderPaperTexture.STARS->"71px 83px, 109px 97px";ReaderPaperTexture.PARCHMENT->"21px 17px, 29px 23px";else->"auto"}
        return "html, #lexi-turn-stage [data-lexi-layer=front], #lexi-turn-stage [data-lexi-layer=reveal] {background-image:$pattern !important;background-size:$size !important;} html > body, #lexi-turn-stage .lexi-clone {background-color:transparent !important;}"
    }
    companion object {
        fun decode(raw: String?): ReaderThemeDecor = runCatching {
            val j=JSONObject(raw ?: "{}")
            val entries=j.optJSONArray("palettes")
            val palettes=buildList {
                for(i in 0 until minOf(entries?.length() ?: 0, 100)){
                    val p=entries?.optJSONObject(i) ?: continue
                    ReaderSavedPalette(p.optString("name"),p.optString("background"),p.optString("text"),
                        p.optString("link"),p.optString("footer")).validated()?.let { add(it) }
                }
            }.distinctBy { it.name.lowercase(Locale.ROOT) }.take(24)
            ReaderThemeDecor(j.optBoolean("override"),readerColorHex(j.optString("footer")).orEmpty(),
                j.optInt("warmth").coerceIn(0,60),j.optInt("dimmer").coerceIn(0,70),
                runCatching{ReaderPaperTexture.valueOf(j.optString("texture"))}.getOrDefault(ReaderPaperTexture.NONE),
                j.optInt("opacity",30).coerceIn(0,100),j.optBoolean("invert"),j.optBoolean("transparent"),palettes,
                readerBackgroundId(j.optString("backgroundId")).orEmpty(),j.optInt("blur").coerceIn(0,3),
                j.optString("lastDayTheme","WARM_SEPIA").take(32),j.optString("lastNightTheme","DARK_SLATE").take(32),
                j.optBoolean("libraryBackground"))
        }.getOrDefault(ReaderThemeDecor())
    }
}


/** Narrow projection avoids recomposing Library when reader-only tone, footer or font changes. */
data class ReaderLibraryTexture(
    val enabled:Boolean=false,
    val texture:ReaderPaperTexture=ReaderPaperTexture.NONE,
    val intensity:Int=0,
    val backgroundId:String="",
    val blur:Int=0
)
internal fun ReaderThemeDecor.libraryTexture():ReaderLibraryTexture =
    if (!applyBackgroundToLibrary || texture==ReaderPaperTexture.NONE) ReaderLibraryTexture()
    else ReaderLibraryTexture(true,texture,textureOpacity,customBackgroundId,backgroundBlur)
