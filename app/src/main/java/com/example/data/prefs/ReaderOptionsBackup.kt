package com.example.data.prefs

import com.example.data.db.BookEntity
import com.example.ui.theme.ReaderThemeMode
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Portable display preferences only. Never copies TTS, audiobook seek, account or storage settings. */
internal object ReaderOptionsBackup {
    const val VERSION = 1

    fun encodeTypography(s: ReaderSettings): JSONObject = JSONObject(ReaderBookTypography.encode(s)).apply {
        // Raw CSS can refer to device-local resources or external URLs. Leave local custom CSS alone.
        remove("css")
    }

    fun decodeTypography(value: JSONObject, current: ReaderSettings, availableFonts: Set<String>): ReaderSettings {
        val safe = JSONObject(value.toString()).apply { remove("css") }
        val decoded = ReaderBookTypography.decode(safe.toString(), current)
        val restored = decoded.copy(typography=decoded.typography.copy(roleFonts=decoded.typography.roleFonts.resolve(availableFonts)))
        return if (restored.fontFamily == ReaderFontFamily.CUSTOM &&
            restored.customFontName !in availableFonts)
            restored.copy(fontFamily = ReaderFontFamily.ORIGINAL, useSerifFont = true, customFontName = "")
        else restored
    }

    fun encodeGlobal(s: ReaderSettings): JSONObject = JSONObject()
        .put("typography", encodeTypography(s))
        .put("theme", s.themeMode.name)
        .put("background", readerColorHex(s.customThemeBgHex))
        .put("text", readerColorHex(s.customThemeTextHex))
        .put("link", readerColorHex(s.customThemeLinkHex))
        .put("mode", s.readingMode.name)
        .put("turnStyle", s.pageTurnStyle.name)
        .put("turnSpeed", s.pageTurnSpeedMs)
        .put("turnSound", s.pageTurnSound)
        .put("statusBar", s.showSystemStatusBar)
        .put("keepAwake", s.keepScreenAwake)
        .put("volumePages", s.volumeKeysTurnPages)
        .put("footer", JSONObject(s.footer.encode()))
        .put("decor", JSONObject(s.themeDecor.encode()).apply { remove("backgroundId") })
        .put("focus", JSONObject(s.focus.encode()))
        .put("gestures", JSONObject(s.gestures.encode()))
        .put("horizontalVerticalChapters", s.horizontalForVerticalChapters)

    // Merge a versioned object into the current valid settings, then pass through the
    // existing bounded codecs. Missing subobjects mean "leave unchanged", not "reset".
    private fun merge(base: String, changes: JSONObject): String = JSONObject(base).apply {
        val keys = keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (changes.has(key) && !changes.isNull(key)) put(key, changes.get(key))
        }
    }.toString()

    fun decodeGlobal(value: JSONObject, current: ReaderSettings, availableFonts: Set<String>): ReaderSettings {
        val typed = value.optJSONObject("typography")?.let { decodeTypography(it, current, availableFonts) } ?: current
        val decor = value.optJSONObject("decor")?.let { incoming ->
            val safe = JSONObject(incoming.toString()).apply { remove("backgroundId") }
            val decoded = ReaderThemeDecor.decode(merge(current.themeDecor.encode(), safe))
            // The image itself is deliberately not in JSON. Preserve the receiver's local custom
            // background token, and never enable a custom texture whose image is absent.
            decoded.copy(
                customBackgroundId = current.themeDecor.customBackgroundId,
                texture = if (decoded.texture == ReaderPaperTexture.CUSTOM) current.themeDecor.texture else decoded.texture,
                backgroundBlur = if (decoded.texture == ReaderPaperTexture.CUSTOM) current.themeDecor.backgroundBlur else decoded.backgroundBlur
            )
        } ?: current.themeDecor
        return typed.copy(
            themeMode = ReaderThemeMode.entries.firstOrNull { it.name == value.optString("theme") } ?: current.themeMode,
            customThemeBgHex = readerColorHex(value.optString("background")) ?: current.customThemeBgHex,
            customThemeTextHex = readerColorHex(value.optString("text")) ?: current.customThemeTextHex,
            customThemeLinkHex = readerColorHex(value.optString("link")) ?: current.customThemeLinkHex,
            readingMode = ReaderMode.entries.firstOrNull { it.name == value.optString("mode") } ?: current.readingMode,
            pageTurnStyle = PageTurnStyle.entries.firstOrNull { it.name == value.optString("turnStyle") } ?: current.pageTurnStyle,
            pageTurnSpeedMs = value.optInt("turnSpeed", current.pageTurnSpeedMs).coerceIn(150,600),
            pageTurnSound = value.optBoolean("turnSound", current.pageTurnSound),
            showSystemStatusBar = value.optBoolean("statusBar", current.showSystemStatusBar),
            keepScreenAwake = value.optBoolean("keepAwake", current.keepScreenAwake),
            volumeKeysTurnPages = value.optBoolean("volumePages", current.volumeKeysTurnPages),
            footer = value.optJSONObject("footer")?.let { ReaderFooterSettings.decode(merge(current.footer.encode(),it)) } ?: current.footer,
            themeDecor = decor,
            focus = value.optJSONObject("focus")?.let { ReaderFocusOptions.decode(merge(current.focus.encode(),it)) } ?: current.focus,
            gestures = value.optJSONObject("gestures")?.let { ReaderGestureOptions.decode(merge(current.gestures.encode(),it)) } ?: current.gestures,
            horizontalForVerticalChapters = value.optBoolean("horizontalVerticalChapters", current.horizontalForVerticalChapters)
        )
    }

    fun identity(book: BookEntity): JSONObject = JSONObject().put("fileKey", book.fileKey)
        .put("title", book.title).put("author", book.author).put("size", book.fileSizeBytes)

    /** Exact file identity first. Across devices, only a unique title/author/size match is safe. */
    class BookResolver(books: List<BookEntity>) {
        private fun norm(s: String) = s.trim().lowercase(Locale.ROOT)
        private data class Identity(val title: String, val author: String, val size: Long)
        private val byFile = books.groupBy { it.fileKey }
        private val byIdentity = books.filter { it.title.isNotBlank() && it.fileSizeBytes > 0L }
            .groupBy { Identity(norm(it.title),norm(it.author),it.fileSizeBytes) }

        fun resolve(raw: JSONObject): Long? {
            val key = raw.optString("fileKey")
            val title = norm(raw.optString("title"))
            val author = norm(raw.optString("author"))
            val size = raw.optLong("size")
            if (key.isNotBlank()) {
                byFile[key]?.singleOrNull()?.let { book ->
                    // An explicitly different known title/author/size is not the same edition.
                    if ((title.isEmpty() || title == norm(book.title)) &&
                        (author.isEmpty() || author == norm(book.author)) &&
                        (size <= 0L || book.fileSizeBytes <= 0L || size == book.fileSizeBytes)) return book.id
                }
            }
            if (title.isBlank() || size <= 0L) return null
            return byIdentity[Identity(title,author,size)]?.singleOrNull()?.id
        }
    }

    data class Profile(val id: Long, val enabled: Boolean, val typography: JSONObject)
    data class Plan(val global: JSONObject?, val profiles: List<Profile>, val skipped: Int)

    fun publisherFontPlan(raw:JSONObject,books:List<BookEntity>):List<Pair<Long,ReaderPublisherFonts>> {
        if(raw.optInt("version",-1)!=VERSION)return emptyList()
        val entries=raw.optJSONArray("publisherFonts")?:return emptyList()
        val resolver=BookResolver(books)
        val resolved=buildList{
            for(i in 0 until minOf(entries.length(),10000)){
                val entry=entries.optJSONObject(i)?:continue
                val id=entry.optJSONObject("book")?.let(resolver::resolve)?:continue
                val mapped=entry.optJSONArray("mappings")?:continue
                val fonts=ReaderPublisherFonts.decode(mapped.toString())
                if(fonts.entries().isNotEmpty())add(id to fonts)
            }
        }
        return resolved.groupBy{it.first}.values.mapNotNull{it.singleOrNull()}
    }

    fun plan(raw: JSONObject, books: List<BookEntity>): Plan? {
        if (raw.optInt("version", -1) != VERSION) return null
        val list = raw.optJSONArray("profiles") ?: JSONArray()
        val resolver = BookResolver(books)
        val resolved = mutableListOf<Profile>()
        for (i in 0 until minOf(list.length(),10000)) {
            val entry = list.optJSONObject(i) ?: continue
            val id = entry.optJSONObject("book")?.let(resolver::resolve) ?: continue
            val style = entry.optJSONObject("typography") ?: continue
            resolved.add(Profile(id,entry.optBoolean("enabled"),style))
        }
        // Conflicting duplicate records are all skipped; the file order cannot choose the winner.
        val unique = resolved.groupBy(Profile::id).values.mapNotNull { it.singleOrNull() }
        return Plan(raw.optJSONObject("global"),unique,list.length()-unique.size)
    }
}

data class ReaderOptionsRestoreSummary(val globalApplied: Boolean = false, val profilesApplied: Int = 0, val profilesSkipped: Int = 0)
