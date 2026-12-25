package com.example.epub

import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.export.EpubExporter
import com.example.tts.PronunciationProcessor
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class ReaderLocationEditsTest {
    private val path="OPS/a.xhtml"
    private val book=7L
    private fun wide()=PronunciationRuleEntity(id=90,findText="Jade",replaceWith="Emerald",bookId=book,
        scope=PronunciationScope.BOOK,kind="TERM",termScope="BOOK",matchCase=true,applyToReaderText=true,applyToAudio=false)
    private fun range(source:String,start:Int,end:Int,replacement:String,ordinal:Int=0,id:Long=1)=
        PronunciationRuleEntity(id=id,findText=source,replaceWith=replacement,bookId=book,scope=PronunciationScope.BOOK,
            kind="TERM",termScope=ReaderParagraphEdits.RANGE_SCOPE,chapterKey=path,occurrenceIndex=ordinal,
            startOffset=start,endOffset=end,applyToReaderText=true,applyToAudio=false,matchCase=true)
    private fun raw(text:String)="<html><body><p>$text</p></body></html>"
    private fun render(html:String,rules:List<PronunciationRuleEntity>)=
        EpubParser.buildWebChapterPayload(0,"",path,html,rules,book,true,captureVisualSearchText=true)
    private fun export(html:String,rules:List<PronunciationRuleEntity>)=
        Jsoup.parse(String(EpubExporter.transformHtmlDocumentBytes(html.toByteArray(),path,book,rules)))

    @Test fun localWordWinsAgainstLongerBookRuleInReaderAndExport() {
        val html=raw("Jade shines. Jade waits.")
        val legacy=range("Jade",0,4,"Jade King").copy(termScope="WORD",sentenceIndex=0,occurrenceIndex=0)
        for(rules in listOf(listOf(legacy,wide()),listOf(wide(),legacy))){
            val reader=Jsoup.parse(render(html,rules).htmlWithSentenceSpans)
            assertEquals("Jade King shines. Emerald waits.",reader.selectFirst("p")!!.text())
            assertEquals("Jade King shines. Emerald waits.",export(html,rules).selectFirst("p")!!.text())
        }
    }

    @Test fun rangeCrossesSentencesAndKeepsIdsAndInlineFormatting() {
        val source="Jade waits. Jade turns."
        val html=raw("Jade <em>waits.</em> Jade turns.")
        val selected=range(source,5,16,"rests. Jade")
        val rules=listOf(wide(),selected)
        val before=render(html,emptyList())
        val after=render(html,rules)
        val reader=Jsoup.parse(after.htmlWithSentenceSpans)
        val exported=export(html,rules)
        assertEquals(before.sentences,after.sentences)
        assertEquals(before.plainText,after.plainText)
        assertEquals("Emerald rests. Jade turns.",reader.selectFirst("p")!!.text())
        assertEquals("Emerald rests. Jade turns.",exported.selectFirst("p")!!.text())
        assertNotNull(reader.selectFirst("em"));assertNotNull(exported.selectFirst("em"))
        assertFalse(exported.outerHtml().contains(ReaderParagraphEdits.LOCAL_MARKER))
        assertEquals(Jsoup.parse(before.htmlWithSentenceSpans).select(".lexi-s").map{it.attr("data-idx")},
            reader.select(".lexi-s").map{it.attr("data-idx")})
    }

    @Test fun twoRangesInSameParagraphApplyToExactOccurrencesOnly() {
        val source="Jade and Jade and Jade."
        val rules=listOf(wide(),range(source,9,13,"gold"),range(source,18,22,"Jade Queen",id=2))
        val expected="Emerald and gold and Jade Queen."
        assertEquals(expected,Jsoup.parse(render(raw("$source</p><p>$source"),rules).htmlWithSentenceSpans).select("p")[0].text())
        val exported=export(raw("$source</p><p>$source"),rules)
        assertEquals(expected,exported.select("p")[0].text())
        assertEquals("Emerald and Emerald and Emerald.",exported.select("p")[1].text())
    }

    @Test fun legacyWordAndNewRangeCoexistWithinOneParagraph() {
        val source="Jade waits. Jade turns."
        val legacy=range("Jade",0,4,"Gold").copy(termScope="WORD",sentenceIndex=0,occurrenceIndex=0)
        val selected=range(source,12,16,"Silver",id=2)
        val rules=listOf(wide(),legacy,selected)
        val expected="Gold waits. Silver turns."
        assertEquals(expected,Jsoup.parse(render(raw(source),rules).htmlWithSentenceSpans).selectFirst("p")!!.text())
        assertEquals(expected,export(raw(source),rules).selectFirst("p")!!.text())
    }

    @Test fun exactParagraphIdentityAndOverlapsFailClosed() {
        val original="Jade and Jade."
        val selected=range(original,0,4,"gold")
        val stale=raw("Jade and another Jade.")
        assertEquals("Emerald and another Emerald.",export(stale,listOf(wide(),selected)).selectFirst("p")!!.text())
        val overlap=range(original,0,8,"conflict",id=2)
        val both=listOf(selected,overlap,wide())
        assertEquals("Emerald and Emerald.",export(raw(original),both).selectFirst("p")!!.text())
        assertEquals("Emerald and Emerald.",Jsoup.parse(render(raw(original),both).htmlWithSentenceSpans).selectFirst("p")!!.text())
    }

    @Test fun mapsDisplayedReplacementToExactOriginalRange() {
        val a=ReaderParagraphEditAnchor(path,0,"Jade waits. Jade turns.")
        val visible="Emerald waits. Emerald turns."
        assertEquals(0 until 4,ReaderSelectionMapping.resolve(a,visible,0,7,listOf(wide()),book))
        assertNull(ReaderSelectionMapping.resolve(a,visible,1,7,listOf(wide()),book))
        val local=range(a.original,0,4,"Gold")
        val updated="Gold waits. Emerald turns."
        assertEquals(12 until 16,ReaderSelectionMapping.resolve(a,updated,12,19,listOf(wide(),local),book))
        assertNull(ReaderSelectionMapping.resolve(a,"Wrong",0,5,listOf(wide()),book))
    }

    @Test fun locationRulesNeverAffectSpeechOrOtherBook() {
        val r=range("Jade awaits.",0,4,"Gold").copy(applyToAudio=true)
        assertEquals("Jade awaits.",PronunciationProcessor.applyAudioRules("Jade awaits.",listOf(r),book))
        assertEquals("Jade awaits.",PronunciationProcessor.applyReaderRules("Jade awaits.",listOf(r),book))
        assertEquals("Jade awaits.",Jsoup.parse(EpubParser.buildWebChapterPayload(0,"",path,raw("Jade awaits."),listOf(r),99L,true)
            .htmlWithSentenceSpans).selectFirst("p")!!.text())
    }
}
