package com.example.data.prefs

import org.json.JSONArray
import org.json.JSONObject

/** Stable identifiers, not localized labels. More always contains the complete catalogue. */
enum class ReaderToolbarAction(val title:String) {
    SEARCH("Search in book"), IMAGES("Images"), BOOKMARK("Bookmark this page"),
    CONTENTS("Contents"), MODE("Reading mode"), DAY_NIGHT("Day / night"), THEMES("Themes"),
    LISTEN("Read aloud"), OPTIONS("Reader options"), PREVIOUS("Previous chapter"), NEXT("Next chapter"),
    MARKS("Bookmarks & highlights"), NOTES("Highlights & notes"), AUTO_SCROLL("Auto-scroll"),
    CAST("Character voices"), EDIT_TEXT("Edit book text"), PRONUNCIATION("Pronunciation rules"),
    READ_ALONG("Read-along audiobook"), EXPORT_BOOK("Export edited book"), CREATE_AUDIO("Create audiobook"),
    SHARE_CHAPTER("Share chapter"),
    BOOK_DETAILS("Book details"), PERFORMANCE("Performance HUD"), CUSTOMIZE("Customize toolbars"),
    BACK_LIBRARY("Back to bookshelf")
}

enum class ToolbarPlacement { TOP, BOTTOM, MENU }

/** Chapter navigation stays at the outside edges only when pinned to the bottom bar. */
fun ReaderToolbarAction.isBottomEdge() = this == ReaderToolbarAction.PREVIOUS || this == ReaderToolbarAction.NEXT

fun pinnedBottomOrder(actions: List<ReaderToolbarAction>): List<ReaderToolbarAction> =
    actions.filter { it == ReaderToolbarAction.PREVIOUS }.take(1) +
        actions.filterNot { it.isBottomEdge() } +
        actions.filter { it == ReaderToolbarAction.NEXT }.take(1)

data class ReaderToolbarSettings(
    val top:List<ReaderToolbarAction> = listOf(ReaderToolbarAction.SEARCH,ReaderToolbarAction.CONTENTS,ReaderToolbarAction.BOOKMARK),
    val bottom:List<ReaderToolbarAction> = listOf(ReaderToolbarAction.PREVIOUS,ReaderToolbarAction.MODE,ReaderToolbarAction.THEMES,
        ReaderToolbarAction.LISTEN,ReaderToolbarAction.OPTIONS,ReaderToolbarAction.NEXT),
    val showSeek:Boolean = false
) {
    fun normalized():ReaderToolbarSettings {
        val above=top.distinct()
        return copy(top=above,bottom=pinnedBottomOrder(bottom.distinct().filterNot{it in above}))
    }
    fun menuOnly():List<ReaderToolbarAction> = ReaderToolbarAction.entries.filterNot{it in top || it in bottom}
    fun placement(action:ReaderToolbarAction)=when(action){
        in top->ToolbarPlacement.TOP
        in bottom->ToolbarPlacement.BOTTOM
        else->ToolbarPlacement.MENU
    }
    fun move(action:ReaderToolbarAction,to:ToolbarPlacement):ReaderToolbarSettings {
        val clean=normalized()
        if(clean.placement(action)==to)return clean
        return clean.copy(top=clean.top.filterNot{it==action}+(if(to==ToolbarPlacement.TOP)listOf(action)else emptyList()),
            bottom=clean.bottom.filterNot{it==action}+(if(to==ToolbarPlacement.BOTTOM)listOf(action)else emptyList())).normalized()
    }
    fun reorder(action:ReaderToolbarAction,delta:Int):ReaderToolbarSettings {
        val clean=normalized()
        fun reordered(items:List<ReaderToolbarAction>):List<ReaderToolbarAction>{
            val i=items.indexOf(action)
            if(i<0)return items
            val j=(i+delta).coerceIn(0,items.lastIndex)
            return items.toMutableList().apply{removeAt(i);add(j,action)}
        }
        // Reorder only the middle shortcuts. Previous/Next can still move to Top
        // or Menu, but while in Bottom their fixed edge positions are not reorderable.
        val middle = clean.bottom.filterNot { it.isBottomEdge() }
        val reorderedBottom = if (action.isBottomEdge()) clean.bottom else
            clean.bottom.filter { it == ReaderToolbarAction.PREVIOUS } + reordered(middle) +
                clean.bottom.filter { it == ReaderToolbarAction.NEXT }
        return clean.copy(top=reordered(clean.top),bottom=reorderedBottom).normalized()
    }
    fun encode():String = normalized().let{
        JSONObject().put("top",JSONArray(it.top.map{a->a.name})).put("bottom",JSONArray(it.bottom.map{a->a.name}))
            .put("showSeek",it.showSeek).toString()
    }
    companion object {
        fun decode(raw:String?):ReaderToolbarSettings = runCatching{
            if(raw.isNullOrBlank())return ReaderToolbarSettings()
            val obj=JSONObject(raw)
            val defaults=ReaderToolbarSettings()
            fun read(key:String,fallback:List<ReaderToolbarAction>):List<ReaderToolbarAction>{
                val arr=obj.optJSONArray(key)?:return fallback
                return (0 until minOf(arr.length(),128)).mapNotNull { i ->
                    ReaderToolbarAction.entries.firstOrNull{it.name==arr.optString(i)}
                }.distinct()
            }
            ReaderToolbarSettings(read("top",defaults.top),read("bottom",defaults.bottom),obj.optBoolean("showSeek",defaults.showSeek)).normalized()
        }.getOrDefault(ReaderToolbarSettings())
    }
}
