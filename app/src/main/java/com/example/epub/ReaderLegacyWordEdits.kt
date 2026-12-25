package com.example.epub

import com.example.data.db.PronunciationRuleEntity
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.util.Locale

/** Existing WORD rows remain supported. Resolve against original source before
 * book-wide rules. New selected passages use exact paragraph source anchors. */
internal object ReaderLegacyWordEdits {
    private fun matching(rules:List<PronunciationRuleEntity>,chapter:String,bookId:Long?) =
        rules.filter { ReaderParagraphEdits.isLegacyWord(it) && it.isEnabled && it.applyToReaderText &&
            it.findText.isNotEmpty() && (bookId==null||it.bookId==bookId) &&
            it.chapterKey.isNotBlank() && it.chapterKey.replace('\\','/').trimStart('/')==chapter.replace('\\','/').trimStart('/') }
    internal fun nodes(root:Node):List<TextNode> = buildList {
        fun walk(node:Node) {
            if(node is Element && node.tagName().lowercase(Locale.ROOT) in setOf("script","style","svg","noscript","rt","rp"))return
            if(node is TextNode){add(node);return}
            node.childNodes().forEach(::walk)
        }
        walk(root)
    }
    private fun hits(text:String,needle:String,matchCase:Boolean):List<Int> = buildList {
        var from=0
        while(from<text.length){
            val i=text.indexOf(needle,from,ignoreCase=!matchCase)
            if(i<0)break
            add(i)
            from=i+needle.length
        }
    }
    data class Hit(val nodes:List<TextNode>,val source:String,val start:Int,val end:Int,val rule:PronunciationRuleEntity)

    fun planReader(root:Element,chapter:String,rules:List<PronunciationRuleEntity>,bookId:Long?):List<Hit> {
        val relevant=matching(rules,chapter,bookId)
        if(relevant.isEmpty())return emptyList()
        val spans=root.select(".lexi-s[data-idx]").groupBy{it.attr("data-idx").toIntOrNull()}
        return relevant.mapNotNull { rule ->
            val fragments=spans[rule.sentenceIndex].orEmpty().flatMap(::nodes)
            val raw=fragments.joinToString(""){it.wholeText}
            val at=rule.startOffset
            val length=rule.findText.length
            val positions=hits(raw,rule.findText,rule.matchCase)
            val safe=if(at in positions&&rule.endOffset-at==length)at else positions.singleOrNull()?:return@mapNotNull null
            Hit(fragments,raw,safe,safe+length,rule)
        }
    }

    /** Snapshot all original occurrences before applying any edit. */
    fun planExport(root:Element,entry:String,rules:List<PronunciationRuleEntity>,bookId:Long?):List<Hit> {
        val relevant=matching(rules,entry,bookId)
        if(relevant.isEmpty())return emptyList()
        val sourceNodes=nodes(root)
        return relevant.mapNotNull{rule->
            var remaining=rule.occurrenceIndex
            if(remaining<0)return@mapNotNull null
            for(node in sourceNodes){
                val original=node.wholeText
                val positions=hits(original,rule.findText,rule.matchCase)
                if(remaining<positions.size){
                    val at=positions[remaining]
                    return@mapNotNull Hit(listOf(node),original,at,at+rule.findText.length,rule)
                }
                remaining-=positions.size
            }
            null
        }
    }

    fun apply(root:Element,plan:List<Hit>) {
        data class Piece(val start:Int,val end:Int,val replacement:String,val hit:Hit)
        val byNode=linkedMapOf<TextNode,MutableList<Piece>>()
        for(hit in plan) {
            if(hit.nodes.any{it.root()!=root.root()||
                (it.parent() as? Element)?.closest("[${ReaderParagraphEdits.EDITED}],[${ReaderParagraphEdits.LOCAL_MARKER}]")!=null}
                ||hit.nodes.joinToString(""){it.wholeText}!=hit.source)continue
            var base=0
            for(node in hit.nodes){
                val len=node.wholeText.length
                if(hit.start<base+len&&hit.end>base){
                    byNode.getOrPut(node){mutableListOf()}.add(Piece((hit.start-base).coerceIn(0,len),
                        (hit.end-base).coerceIn(0,len),if(hit.start>=base)hit.rule.replaceWith else "",hit))
                }
                base+=len
            }
        }
        // Conflicting historical rows don't compete by creation time.
        val conflicts=mutableSetOf<Hit>()
        byNode.values.forEach { edits ->
            val sorted=edits.sortedBy{it.start}
            sorted.forEachIndexed { i,a ->
                for(b in sorted.drop(i+1)){
                    if(b.start>=a.end)break
                    conflicts.add(a.hit);conflicts.add(b.hit)
                }
            }
        }
        for((node,allEdits) in byNode){
            val edits=allEdits.filterNot{it.hit in conflicts}
            if(edits.isEmpty())continue
            var cursor=0
            val original=node.wholeText
            for(edit in edits.sortedBy{it.start}){
                if(edit.start>cursor)node.before(TextNode(original.substring(cursor,edit.start)))
                if(edit.replacement.isNotEmpty())node.before(Element("span").attr(ReaderParagraphEdits.LOCAL_MARKER,"true").text(edit.replacement))
                cursor=edit.end
            }
            if(cursor<original.length)node.before(TextNode(original.substring(cursor)))
            node.remove()
        }
    }
}
