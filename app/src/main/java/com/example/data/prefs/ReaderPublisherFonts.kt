package com.example.data.prefs

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** One named publisher family mapped to a reader-owned, known-safe font. No CSS selectors stored. */
data class ReaderPublisherFontMapping(val family: String, val font: ReaderRoleFont)

/** Book-scoped mapping, independent of the book's whole typography-profile switch. */
data class ReaderPublisherFonts(val mappings: List<ReaderPublisherFontMapping> = emptyList()) {
    fun entries(): List<ReaderPublisherFontMapping> = mappings.mapNotNull { item ->
        val name = cleanPublisherFamily(item.family) ?: return@mapNotNull null
        if (item.font.family == ReaderFontFamily.ORIGINAL || item.font.cssStack("LexiPublisher") == null) null
        else ReaderPublisherFontMapping(name,item.font)
    }.distinctBy { publisherFamilyKey(it.family) }.take(24)

    fun chosen(family:String): ReaderRoleFont =
        entries().firstOrNull { publisherFamilyKey(it.family)==publisherFamilyKey(family) }?.font ?: ReaderRoleFont()

    fun withMapping(family:String,font:ReaderRoleFont):ReaderPublisherFonts {
        val name=cleanPublisherFamily(family) ?: return this
        val result=entries().filterNot { publisherFamilyKey(it.family)==publisherFamilyKey(name) }.toMutableList()
        if(font.family!=ReaderFontFamily.ORIGINAL && font.cssStack("LexiPublisher")!=null)
            result.add(ReaderPublisherFontMapping(name,font))
        return ReaderPublisherFonts(result.take(24))
    }

    fun withoutDeleted(name:String)=ReaderPublisherFonts(entries().filterNot{it.font.safeCustomName()==name})
    fun resolve(installed:Set<String>)=ReaderPublisherFonts(entries().map{it.copy(font=it.font.resolve(installed))}).let{ReaderPublisherFonts(it.entries())}

    /** JSON data only: fixed font stacks and aliases; no CSS selectors or source snippets. */
    fun encode()=JSONArray(entries().map{JSONObject().put("family",it.family).put("font",it.font.encode())}).toString()

    companion object {
        fun decode(raw:String?):ReaderPublisherFonts=runCatching{
            val arr=JSONArray(raw ?: "[]")
            val mapped=buildList{
                for(i in 0 until minOf(arr.length(),48)){
                    val obj=arr.optJSONObject(i)?:continue
                    val family=cleanPublisherFamily(obj.optString("family"))?:continue
                    add(ReaderPublisherFontMapping(family,ReaderRoleFont.decode(obj.optJSONObject("font"))))
                }
            }
            ReaderPublisherFonts(ReaderPublisherFonts(mapped).entries())
        }.getOrDefault(ReaderPublisherFonts())
    }
}

private val publisherWhitespace=Regex("\\s+")
internal fun cleanPublisherFamily(raw:String):String? {
    val name=raw.trim().replace(publisherWhitespace," ")
    if(name.isBlank() || name.length>96 || name.any{it.isISOControl() || it in "{};<>"} ||
        name.lowercase(Locale.ROOT) in setOf("inherit","initial","unset","revert","revert-layer","default") ||
        name.contains('\\'))return null
    return name
}
internal fun publisherFamilyKey(name:String)=cleanPublisherFamily(name)?.lowercase(Locale.ROOT).orEmpty()
