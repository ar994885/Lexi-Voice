package com.example.epub

import com.example.data.db.PronunciationRuleEntity
import com.example.tts.PronunciationProcessor
import com.example.tts.SpokenTextBuilder
import com.example.tts.SpokenSegment

/** Map a visible selection back to its untouched source. Verify the reconstructed
 * display exactly; a publisher layout or local edit we cannot map is not guessed. */
internal object ReaderSelectionMapping {
    /** For saved WORD rows, derive a paragraph coordinate only when its sentence
     * and exact source text agree. This lets the existing row be edited in place. */
    fun projectLegacy(para:ReaderParagraph,chapterKey:String,rules:List<PronunciationRuleEntity>,bookId:Long):List<PronunciationRuleEntity> {
        val anchor=para.editAnchor?:return emptyList()
        val explicit=ReaderParagraphEdits.RangeIndex(rules,bookId).find(anchor)
        return rules.filter{ReaderParagraphEdits.isLegacyWord(it)&&it.isEnabled&&it.applyToReaderText&&
            it.chapterKey==chapterKey&&it.bookId==bookId}.mapNotNull{rule->
            val sentence=para.sentences.firstOrNull{it.globalIndex==rule.sentenceIndex}?:return@mapNotNull null
            val a=sentence.startInParagraph+rule.startOffset
            val b=a+rule.findText.length
            if(rule.startOffset<0||!ReaderParagraphEdits.validRange(anchor.original,a,b)||
                anchor.original.substring(a,b)!=rule.findText||explicit.any{it.startOffset<b&&a<it.endOffset})return@mapNotNull null
            rule.copy(termScope=ReaderParagraphEdits.RANGE_SCOPE,findText=anchor.original,chapterKey=anchor.chapterKey,
                occurrenceIndex=anchor.ordinal,startOffset=a,endOffset=b)
        }
    }

    fun resolve(anchor:ReaderParagraphEditAnchor,visible:String,start:Int,end:Int,
                rules:List<PronunciationRuleEntity>,bookId:Long?):IntRange? {
        if(!ReaderParagraphEdits.validRange(visible,start,end))return null
        val original=anchor.original
        val local=ReaderParagraphEdits.RangeIndex(rules,bookId).find(anchor)
        if(ReaderParagraphEdits.Index(rules,bookId).find(anchor)!=null)return null
        if(local.isEmpty() && visible==original)return start until end
        val broad=PronunciationProcessor.readerMappingRulesFor(rules,bookId)
        data class Piece(val sourceStart:Int,val sourceEnd:Int,val outStart:Int,val outEnd:Int,val exact:Boolean)
        val pieces=mutableListOf<Piece>()
        val display=StringBuilder()
        fun appendGap(a:Int,b:Int){
            val segment=SpokenTextBuilder.build(original.substring(a,b),broad,sanitize=false)
            if(!segment.mapped)return
            val out=display.length
            display.append(segment.text)
            segment.segments.forEach{p->pieces.add(Piece(a+p.displayStart,a+p.displayEnd,
                out+p.spokenStart,out+p.spokenEnd,p.kind==SpokenSegment.Kind.KEPT))}
        }
        var cursor=0
        for(rule in local){
            appendGap(cursor,rule.startOffset)
            val out=display.length
            display.append(rule.replaceWith)
            pieces.add(Piece(rule.startOffset,rule.endOffset,out,display.length,false))
            cursor=rule.endOffset
        }
        appendGap(cursor,original.length)
        if(display.toString()!=visible)return null
        val first=pieces.firstOrNull{start>=it.outStart&&start<it.outEnd}?:return null
        val last=pieces.lastOrNull{end>it.outStart&&end<=it.outEnd}?:return null
        // A partial selection inside a substituted word is ambiguous. Select
        // the entire substitution, or expand to its paragraph instead.
        if(!first.exact&&start!=first.outStart || !last.exact&&end!=last.outEnd)return null
        val a=if(first.exact)first.sourceStart+start-first.outStart else first.sourceStart
        val b=if(last.exact)last.sourceStart+end-last.outStart else last.sourceEnd
        return if(ReaderParagraphEdits.validRange(original,a,b))a until b else null
    }
}
