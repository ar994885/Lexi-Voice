package com.example.epub

import com.example.data.db.PronunciationRuleEntity
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs

/** A verified source paragraph, never a guessed text match elsewhere in the book. */
data class ReaderParagraphEditAnchor(
    val chapterKey: String,
    val ordinal: Int,
    val original: String,
    val formatted: Boolean = false
)

/**
 * Paragraph edit engine shared by the reader and edited-EPUB export.
 * The source is never rewritten. Basic presentational inline runs can be edited
 * without dropping their tags/attributes; links, ruby, images, semantic/speaker
 * tags stay outside the allowed whole-paragraph edit surface.
 */
internal object ReaderParagraphEdits {
    private const val SOURCE = "data-lexi-paragraph-source"
    private const val ORDINAL = "data-lexi-paragraph-ordinal"
    const val EDITED = "data-lexi-paragraph-edited"
    const val SCOPE = "PARAGRAPH"
    const val RANGE_SCOPE = "RANGE"
    const val LOCAL_MARKER = "data-lexi-local-edit"
    fun isRangeRule(rule: PronunciationRuleEntity) = rule.kind == "TERM" && rule.termScope == RANGE_SCOPE
    fun isLocationRule(rule: PronunciationRuleEntity) = isParagraphRule(rule) || isRangeRule(rule)
    fun isLegacyWord(rule: PronunciationRuleEntity) = rule.kind=="TERM" && rule.termScope=="WORD"
    fun isLocalRule(rule: PronunciationRuleEntity) = isLocationRule(rule) || isLegacyWord(rule)
    fun labelText(rule: PronunciationRuleEntity): String =
        if (isRangeRule(rule)) rule.findText.substring(rule.startOffset.coerceIn(0,rule.findText.length),
            rule.endOffset.coerceIn(rule.startOffset.coerceIn(0,rule.findText.length),rule.findText.length))
        else rule.findText

    const val MAX_LENGTH = 20_000
    private val whitespace = Regex("\\s+")

    private fun normalize(text: String) = text.replace(whitespace, " ").trim()
    fun isParagraphRule(rule: PronunciationRuleEntity) = rule.kind == "TERM" && rule.termScope == SCOPE
    private val formattingTags=setOf("em","strong","i","b","u","s","strike","small","sup","sub","mark","span")
    private val safeInlineAttributes=setOf("class","style","id","lang","xml:lang","dir","title")
    private fun semanticMarker(el:Element)=el.hasAttr("data-speaker")||el.hasAttr("data-thinker")||el.hasAttr("data-character")||
        el.hasAttr("hidden")||el.attr("aria-hidden").equals("true",true)
    private fun textNodes(root:Node):List<TextNode> = buildList{
        fun walk(node:Node){
            if(node is TextNode){add(node);return}
            node.childNodes().forEach(::walk)
        }
        walk(root)
    }
    private fun eligible(p: Element):Boolean {
        if(!p.tagName().equals("p",true)||p.childNodeSize()==0||semanticMarker(p))return false
        val normalized=normalize(p.text())
        if(normalized.isBlank()||normalized.length>MAX_LENGTH)return false
        if(p.childNodes().all{it is TextNode})return true
        // Any link, image, ruby, semantic span, hidden material or non-formatting child
        // makes this paragraph ineligible. Preserve original tags and attributes exactly.
        if(p.allElements.drop(1).any{el->
            el.tagName().lowercase(Locale.ROOT) !in formattingTags || semanticMarker(el) ||
                el.attributes().asList().any{it.key.lowercase(Locale.ROOT) !in safeInlineAttributes}
        })return false
        val nodes=textNodes(p)
        if(nodes.isEmpty()||nodes.sumOf{it.wholeText.length.toLong()}>MAX_LENGTH*4L)return false
        return normalizedRaw(nodes.joinToString(""){it.wholeText}).text==normalized
    }

    /** Add source ordinals to the private intermediate document before merging fragments. */
    fun markSource(root: Element, sourceKey: String) {
        root.select("[$SOURCE],[$ORDINAL],[$EDITED],[$LOCAL_MARKER]").forEach {
            it.removeAttr(SOURCE).removeAttr(ORDINAL).removeAttr(EDITED).removeAttr(LOCAL_MARKER)
        }
        root.select("p").forEachIndexed { index, p ->
            if (eligible(p)) p.attr(SOURCE, sourceKey).attr(ORDINAL,index.toString())
        }
    }

    fun anchor(p: Element): ReaderParagraphEditAnchor? {
        if (!eligible(p)) return null
        val path = p.attr(SOURCE)
        val ordinal = p.attr(ORDINAL).toIntOrNull() ?: return null
        if (path.isBlank() || ordinal < 0) return null
        return ReaderParagraphEditAnchor(path,ordinal,normalize(p.text()),p.childrenSize()>0)
    }

    fun clearSource(root: Element) {
        root.select("[$SOURCE],[$ORDINAL]").forEach { it.removeAttr(SOURCE).removeAttr(ORDINAL) }
    }

    class Index(rules: List<PronunciationRuleEntity>, bookId: Long?) {
        private val byAnchor = rules.filter {
            isParagraphRule(it) && it.isEnabled && it.applyToReaderText &&
                (bookId == null || it.bookId == bookId) &&
                it.chapterKey.isNotBlank() && it.occurrenceIndex >= 0 &&
                it.replaceWith.isNotBlank() && it.replaceWith.length <= MAX_LENGTH
        }.groupBy { it.chapterKey to it.occurrenceIndex }

        fun find(anchor: ReaderParagraphEditAnchor): PronunciationRuleEntity? =
            byAnchor[anchor.chapterKey to anchor.ordinal]?.singleOrNull()
                ?.takeIf { normalize(it.findText) == anchor.original }
    }

    /** Range records share the exact source identity of whole-paragraph edits. The
     * full original paragraph is stored as verification; offsets identify only the
     * selected section. Disjoint records may coexist. Ambiguous overlaps fail closed. */
    class RangeIndex(rules: List<PronunciationRuleEntity>, bookId: Long?) {
        private val byAnchor = rules.filter { isRangeRule(it) && it.isEnabled && it.applyToReaderText &&
            (bookId == null || it.bookId == bookId) &&
            it.chapterKey.isNotBlank() && it.occurrenceIndex >= 0 && it.replaceWith.length <= MAX_LENGTH }
            .groupBy { it.chapterKey to it.occurrenceIndex }

        fun find(anchor: ReaderParagraphEditAnchor): List<PronunciationRuleEntity> {
            val matching=byAnchor[anchor.chapterKey to anchor.ordinal].orEmpty().filter {
                it.findText==anchor.original && validRange(anchor.original,it.startOffset,it.endOffset)
            }.sortedBy { it.startOffset }
            return if(matching.zipWithNext().any { (a,b)->a.endOffset>b.startOffset }) emptyList() else matching
        }
    }

    fun validRange(text:String,start:Int,end:Int):Boolean =
        start>=0 && end>start && end<=text.length &&
            !(start>0 && Character.isLowSurrogate(text[start]) && Character.isHighSurrogate(text[start-1])) &&
            !(end<text.length && Character.isLowSurrogate(text[end]) && Character.isHighSurrogate(text[end-1]))

    /** Plan all edits from one untouched source snapshot. Each affected text node is
     * replaced once, protecting the replacement without altering adjacent text. */
    fun applyRanges(root:Element, anchor:ReaderParagraphEditAnchor,rules:List<PronunciationRuleEntity>):Boolean {
        if(rules.isEmpty())return false
        val nodes=textNodes(root).filter{it.wholeText.isNotEmpty()}
        val raw=nodes.joinToString(""){it.wholeText}
        val mapped=normalizedRaw(raw)
        if(mapped.text!=anchor.original)return false
        data class RawEdit(val start:Int,val end:Int,val replacement:String)
        val edits=rules.sortedBy{it.startOffset}.map { rule ->
            if(!validRange(mapped.text,rule.startOffset,rule.endOffset))return false
            RawEdit(mapped.starts[rule.startOffset],mapped.ends[rule.endOffset-1],rule.replaceWith)
        }
        if(edits.zipWithNext().any{(a,b)->a.end>b.start})return false
        var base=0
        for(node in nodes){
            val rawText=node.wholeText
            val next=base+rawText.length
            val touching=edits.filter{it.start<next&&it.end>base}
            if(touching.isNotEmpty()){
                var cursor=0
                for(edit in touching){
                    val a=(edit.start-base).coerceIn(0,rawText.length)
                    val b=(edit.end-base).coerceIn(a,rawText.length)
                    if(a>cursor)node.before(TextNode(rawText.substring(cursor,a)))
                    if(edit.start>=base&&edit.replacement.isNotEmpty())
                        node.before(Element("span").attr(LOCAL_MARKER,"true").text(edit.replacement))
                    cursor=b
                }
                if(cursor<rawText.length)node.before(TextNode(rawText.substring(cursor)))
                node.remove()
            }
            base=next
        }
        return true
    }

    /** A legacy word in a paragraph with new selections can share the same
     * original-coordinate plan. Only a newer overlapping selection supersedes it. */
    fun mergeLegacyRanges(root:Element,anchor:ReaderParagraphEditAnchor,
                          ranges:List<PronunciationRuleEntity>,legacy:MutableList<ReaderLegacyWordEdits.Hit>):List<PronunciationRuleEntity>{
        if(ranges.isEmpty()||legacy.isEmpty())return ranges
        val sourceNodes=textNodes(root).filter{it.wholeText.isNotEmpty()}
        val raw=sourceNodes.joinToString(""){it.wholeText}
        val normalized=normalizedRaw(raw)
        if(normalized.text!=anchor.original)return ranges
        val bases=java.util.IdentityHashMap<TextNode,Int>()
        var base=0
        sourceNodes.forEach{bases[it]=base;base+=it.wholeText.length}
        val combined=ranges.toMutableList()
        val iterator=legacy.iterator()
        while(iterator.hasNext()){
            val hit=iterator.next()
            if(hit.nodes.any{!bases.containsKey(it)})continue
            iterator.remove()
            var offset=0
            var start=-1;var end=-1
            for(node in hit.nodes){
                val next=offset+node.wholeText.length
                if(hit.start>=offset&&hit.start<next)start=bases.getValue(node)+hit.start-offset
                if(hit.end>offset&&hit.end<=next)end=bases.getValue(node)+hit.end-offset
                offset=next
            }
            val a=normalized.starts.indexOf(start)
            val b=normalized.ends.indexOf(end)+1
            if(!validRange(anchor.original,a,b)||combined.any{it.startOffset<b&&a<it.endOffset})continue
            combined.add(hit.rule.copy(findText=anchor.original,termScope=RANGE_SCOPE,
                startOffset=a,endOffset=b,occurrenceIndex=anchor.ordinal,chapterKey=anchor.chapterKey))
        }
        return combined
    }

    fun applyExportRanges(root: Element, sourceKey: String, rules: List<PronunciationRuleEntity>, bookId: Long?,
                          legacy:MutableList<ReaderLegacyWordEdits.Hit> = mutableListOf()) {
        if(rules.none(::isRangeRule))return
        val ranges=RangeIndex(rules,bookId)
        val paragraphs=Index(rules,bookId)
        root.select("p").forEachIndexed { ordinal,p ->
            if(eligible(p)){
                val anchor=ReaderParagraphEditAnchor(sourceKey,ordinal,normalize(p.text()),p.childrenSize()>0)
                if(paragraphs.find(anchor)==null)applyRanges(p,anchor,mergeLegacyRanges(p,anchor,ranges.find(anchor),legacy))
            }
        }
    }

    data class ExportTarget(val element: Element, val replacement: String, val formattedCopy:Element?=null)
    /** Resolve on untouched XHTML before any other edits; conflicts fail closed. */
    fun exportTargets(root: Element, sourceKey: String, rules: List<PronunciationRuleEntity>, bookId: Long?): List<ExportTarget> {
        if (rules.none(::isParagraphRule)) return emptyList()
        val index = Index(rules,bookId)
        return root.select("p").mapIndexedNotNull { ordinal,p ->
            if (!eligible(p)) return@mapIndexedNotNull null
            val anchor = ReaderParagraphEditAnchor(sourceKey,ordinal,normalize(p.text()),p.childrenSize()>0)
            val rule = index.find(anchor) ?: return@mapIndexedNotNull null
            // Prepare against untouched XHTML, before the legacy word rule engine
            // runs. The local paragraph edit wins only within this one source block.
            val formattedCopy=if(anchor.formatted) {
                val copy=p.clone()
                if(!rewriteFormatted(copy,anchor.original,rule.replaceWith))return@mapIndexedNotNull null
                copy
            }else null
            ExportTarget(p,rule.replaceWith,formattedCopy)
        }
    }

    private data class NormalizedRaw(val text:String,val starts:IntArray,val ends:IntArray)

    /** Map each collapsed display character back to existing raw text-node offsets. */
    private fun normalizedRaw(raw:String):NormalizedRaw {
        val text=StringBuilder()
        val starts=IntArray(raw.length)
        val ends=IntArray(raw.length)
        var i=0
        fun space(c:Char)=c.isWhitespace()||c=='\u00a0'
        while(i<raw.length){
            if(space(raw[i])){
                val start=i
                while(i<raw.length&&space(raw[i]))i++
                if(text.isNotEmpty()&&i<raw.length){
                    starts[text.length]=start;ends[text.length]=i;text.append(' ')
                }
            }else{
                starts[text.length]=i;ends[text.length]=i+1;text.append(raw[i++])
            }
        }
        return NormalizedRaw(text.toString(),starts.copyOf(text.length),ends.copyOf(text.length))
    }

    /**
     * Treat replacement as a normal text edit: keep unchanged raw prefix/suffix,
     * modify only the differing range of existing text nodes, and inherit inserted
     * text styling from the edit boundary. No element or attribute is removed.
     * For reader DOM the same existing .lexi-s IDs remain; altered prose is visual
     * only and word timing may no longer match the original spoken text.
     */
    fun rewriteFormatted(root:Element, original:String, replacement:String):Boolean {
        if(replacement.isBlank()||replacement.length>MAX_LENGTH)return false
        val nodes=textNodes(root).filter{it.wholeText.isNotEmpty()}
        if(nodes.isEmpty()||nodes.sumOf{it.wholeText.length.toLong()}>MAX_LENGTH*4L)return false
        val raw=nodes.joinToString(""){it.wholeText}
        val visible=normalizedRaw(raw)
        val old=visible.text
        if(old!=normalize(original)||old.isEmpty())return false
        if(old==replacement)return true
        var prefix=0
        while(prefix<minOf(old.length,replacement.length)&&old[prefix]==replacement[prefix])prefix++
        // Never split a UTF-16 surrogate pair when one emoji is replaced by another.
        if(prefix>0&&prefix<old.length&&Character.isHighSurrogate(old[prefix-1])&&Character.isLowSurrogate(old[prefix]))prefix--
        var oldEnd=old.length;var newEnd=replacement.length
        while(oldEnd>prefix&&newEnd>prefix&&old[oldEnd-1]==replacement[newEnd-1]){oldEnd--;newEnd--}
        if(oldEnd>0&&oldEnd<old.length&&newEnd<replacement.length&&Character.isHighSurrogate(old[oldEnd-1])&&Character.isLowSurrogate(old[oldEnd])){
            oldEnd++;newEnd++
        }
        val rawStart=if(prefix<old.length)visible.starts[prefix]else visible.ends.last()
        val rawEnd=if(oldEnd>prefix)visible.ends[oldEnd-1]else rawStart
        val added=replacement.substring(prefix,newEnd)
        val offsets=IntArray(nodes.size+1)
        nodes.forEachIndexed{i,node->offsets[i+1]=offsets[i]+node.wholeText.length}
        var target=nodes.indices.firstOrNull{rawStart<offsets[it+1]}?:nodes.lastIndex
        // A gap between generated sentence spans is not a content anchor. At a
        // boundary insert into the preceding sentence rather than invent a new ID.
        fun inSentence(node:TextNode):Boolean=(node.parent() as? Element)?.closest(".lexi-s")!=null
        val readerHasSpans=root.selectFirst(".lexi-s")!=null
        if(readerHasSpans && !inSentence(nodes[target])){
            if(target>0&&rawStart==offsets[target]&&inSentence(nodes[target-1]))target--
            else if(added.isNotEmpty())return false
        }
        val changes=nodes.mapIndexed{i,node->
            val text=node.wholeText
            val a=(rawStart-offsets[i]).coerceIn(0,text.length)
            val b=(rawEnd-offsets[i]).coerceIn(a,text.length)
            if(i==target||a!=b)text.substring(0,a)+(if(i==target)added else "")+text.substring(b)else text
        }
        // Fail closed if an unusual source layout would not display the requested prose.
        if(normalizedRaw(changes.joinToString("")).text!=normalizedRaw(replacement).text)return false
        nodes.forEachIndexed{i,node->if(node.wholeText!=changes[i])node.text(changes[i])}
        return true
    }

    /**
     * Split display text across the existing sentence IDs without changing their count.
     * Prefer actual new sentence boundaries when they match; otherwise cut proportionally
     * at spaces. This is a visual edit only: original spoken text/ids and cast stay intact.
     */
    fun displayChunks(replacement: String, originals: List<String>): List<String> {
        if (originals.isEmpty()) return emptyList()
        if (originals.size == 1) return listOf(replacement)
        val iterator = BreakIterator.getSentenceInstance(Locale.ROOT)
        iterator.setText(replacement)
        val segments = buildList {
            var start = iterator.first()
            var end = iterator.next()
            while (end != BreakIterator.DONE) {
                add(replacement.substring(start,end))
                start = end; end = iterator.next()
            }
        }
        if (segments.size == originals.size) return segments
        val boundaries = buildList {
            add(0)
            for (i in 1 until replacement.length) {
                if (replacement[i-1].isWhitespace() && !replacement[i].isWhitespace()) add(i)
            }
            add(replacement.length)
        }
        // Monotonic search; O(words + sentences), no repeated full-text scan.
        val total = originals.sumOf { it.length.coerceAtLeast(1).toLong() }
        var consumed = 0L
        var cut = 0
        var cursor = 0
        return originals.mapIndexed { idx, original ->
            consumed += original.length.coerceAtLeast(1)
            val end = if (idx == originals.lastIndex) replacement.length else {
                val target = (replacement.length.toLong() * consumed / total).toInt()
                while (cursor + 1 < boundaries.size &&
                    abs(boundaries[cursor+1]-target) <= abs(boundaries[cursor]-target)) cursor++
                boundaries[cursor].coerceAtLeast(cut)
            }
            replacement.substring(cut,end).also { cut=end }
        }
    }
}
