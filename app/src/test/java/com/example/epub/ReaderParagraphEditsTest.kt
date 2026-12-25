package com.example.epub

import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import com.example.export.EpubExporter
import com.example.tts.PronunciationProcessor
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class ReaderParagraphEditsTest {
    private fun rule(path:String,ordinal:Int,original:String,replacement:String,enabled:Boolean=true,id:Long=1)=
        PronunciationRuleEntity(id=id,findText=original,replaceWith=replacement,bookId=7,scope=PronunciationScope.BOOK,
            kind="TERM",termScope="PARAGRAPH",matchCase=true,wholeWordOnly=false,applyToReaderText=true,
            applyToAudio=false,chapterKey=path,occurrenceIndex=ordinal,isEnabled=enabled)

    @Test fun plainParagraphEditPreservesSpokenTextSentenceIdsAndPublisherMarkup(){
        val html="""<html><body><h1>Heading</h1><p class="keep">One sentence. Another sentence.</p>
            <p>One sentence. Another sentence.</p><p><em>Keep</em> this.</p><p><span data-speaker="person">Hello.</span></p></body></html>"""
        val chapter="OPS/c1.xhtml"
        val before=EpubParser.buildWebChapterPayload(0,"Heading",chapter,html,bookId=7,paragraphEditAnchors=true)
        val edit=rule(chapter,0,"One sentence. Another sentence.","Edited once. And twice.")
        val after=EpubParser.buildWebChapterPayload(0,"Heading",chapter,html,listOf(edit),7,true)
        assertEquals(before.sentences,after.sentences)
        assertEquals(before.plainText,after.plainText)
        assertEquals(before.paragraphs,after.paragraphs)
        val body=Jsoup.parse(after.htmlWithSentenceSpans)
        assertEquals("Edited once. And twice.",body.select("p")[0].text())
        assertEquals("keep",body.select("p")[0].className())
        assertEquals("One sentence. Another sentence.", body.select("p")[1].text())
        assertEquals("Keep",body.selectFirst("em")!!.text())
        assertEquals("person", body.selectFirst("[data-speaker]")!!.attr("data-speaker"))
        assertTrue(body.select("[data-lexi-paragraph-source],[data-lexi-paragraph-ordinal]").isEmpty())
        assertEquals(before.sentences.map{it.globalIndex}.toSet(),body.select(".lexi-s").map{it.attr("data-idx").toInt()}.toSet())
        assertEquals(3,after.paragraphs.count{it.editAnchor!=null})
        assertTrue(after.paragraphs.any{it.editAnchor?.formatted==true})
    }

    @Test fun exactSourceAndOrdinalRequiredAndConflictsFailClosed(){
        val raw="<html><body><p>Same text.</p><p>Same text.</p><p><strong>Same text.</strong></p></body></html>"
        val path="OPS/part.xhtml"
        val chosen=rule(path,1,"Same text.","Unique change.")
        fun render(rules:List<PronunciationRuleEntity>, key:String=path)=
            Jsoup.parse(EpubParser.buildWebChapterPayload(0,"",key,raw,rules,7,true).htmlWithSentenceSpans).select("p").map{it.text()}
        assertEquals(listOf("Same text.","Unique change.","Same text."),render(listOf(chosen)))
        val unchanged=listOf("Same text.","Same text.","Same text.")
        assertEquals(unchanged,render(listOf(chosen),"OPS/other.xhtml"))
        assertEquals(unchanged,render(listOf(chosen.copy(findText="Different original."))))
        assertEquals(listOf("Same text.","Same text.","Unique change."),render(listOf(chosen.copy(occurrenceIndex=2))))
        assertEquals(unchanged,render(listOf(chosen,chosen.copy(id=2,replaceWith="Conflict"))))
        assertEquals(unchanged,render(listOf(chosen.copy(isEnabled=false))))
    }

    @Test fun exportedParagraphHasSameTargetAndDoesNotAffectOtherDocumentsOrTitle(){
        val raw="""<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>Same text.</title></head><body>
            <p>Same text.</p><p class="publisher">Same text.</p><p><em>Same text.</em></p></body></html>"""
        val edit=rule("OPS/part.xhtml",1,"Same text.","Changed text.")
        val rendered=EpubExporter.transformHtmlDocumentBytes(raw.toByteArray(),"OPS/part.xhtml",7,listOf(edit))
        val doc=Jsoup.parse(String(rendered))
        assertEquals("Same text.",doc.title())
        assertEquals(listOf("Same text.","Changed text.","Same text."),doc.select("p").map{it.text()})
        assertEquals("publisher",doc.select("p")[1].className())
        assertEquals("Same text.",doc.selectFirst("em")!!.text())
        val other=Jsoup.parse(String(EpubExporter.transformHtmlDocumentBytes(raw.toByteArray(),"OPS/other.xhtml",7,listOf(edit))))
        assertTrue(other.select("p").all{it.text()=="Same text."})
    }

    @Test fun mergedFragmentAnchorsUseOriginalFileAndParagraphOrdinal(){
        val doc=Jsoup.parse("<body><p>First chapter fragment.</p></body>")
        val second=Jsoup.parse("<body><p>Continuation.</p><p>Another paragraph.</p></body>")
        ReaderParagraphEdits.markSource(doc.body(),"OPS/c1.xhtml")
        ReaderParagraphEdits.markSource(second.body(),"OPS/c1_part2.xhtml")
        second.body().childNodes().toList().forEach { doc.body().appendChild(it) }
        val edit=rule("OPS/c1_part2.xhtml",0,"Continuation.","Changed continuation.")
        val payload=EpubParser.buildWebChapterPayload(0,"","OPS/c1.xhtml",doc.outerHtml(),listOf(edit),7,true,true)
        val anchors=payload.paragraphs.mapNotNull{it.editAnchor}
        assertEquals(listOf("OPS/c1.xhtml","OPS/c1_part2.xhtml","OPS/c1_part2.xhtml"),anchors.map{it.chapterKey})
        assertEquals(listOf(0,0,1),anchors.map{it.ordinal})
        assertEquals(listOf("First chapter fragment.","Changed continuation.","Another paragraph."),
            Jsoup.parse(payload.htmlWithSentenceSpans).select("p").map{it.text()})
    }

    @Test fun formattedParagraphPreservesInlineTagsAndSentenceIdsInReaderAndExport(){
        val raw="""<html><body><p class="story">A <em class="emphasis">cold</em> sweat dripped. <strong>Another thought.</strong></p>
            <p><a href="else.xhtml">Link</a> here.</p><p><ruby>字<rt>zi</rt></ruby> text.</p>
            <p><span data-speaker="hero">Speech.</span></p><p><img src="cover.png"/> Image.</p></body></html>"""
        val source="OPS/one.xhtml"
        val before=EpubParser.buildWebChapterPayload(0,"",source,raw,bookId=7,paragraphEditAnchors=true)
        val anchor=before.paragraphs.first{it.editAnchor!=null}.editAnchor!!
        assertTrue(anchor.formatted)
        assertEquals(1,before.paragraphs.count{it.editAnchor!=null})
        val edit=rule(source,0,"A cold sweat dripped. Another thought.","A warm sweat dripped. Another thought.")
        val after=EpubParser.buildWebChapterPayload(0,"",source,raw,listOf(edit),7,true)
        assertEquals(before.sentences,after.sentences)
        assertEquals(before.plainText,after.plainText)
        val rendered=Jsoup.parse(after.htmlWithSentenceSpans)
        assertEquals("warm",rendered.selectFirst("em.emphasis")!!.text())
        assertEquals("Another thought.",rendered.selectFirst("strong")!!.text())
        assertEquals("else.xhtml",rendered.selectFirst("a")!!.attr("href"))
        assertEquals("hero",rendered.selectFirst("[data-speaker]")!!.attr("data-speaker"))
        val origIds=Jsoup.parse(before.htmlWithSentenceSpans).select(".lexi-s").map{it.attr("data-idx")}
        assertEquals(origIds,rendered.select(".lexi-s").map{it.attr("data-idx")})
        val exported=Jsoup.parse(String(EpubExporter.transformHtmlDocumentBytes(raw.toByteArray(),source,7,listOf(edit))))
        assertEquals("warm",exported.selectFirst("em.emphasis")!!.text())
        assertEquals("Another thought.",exported.selectFirst("strong")!!.text())
        assertEquals("story",exported.selectFirst("p")!!.className())
        assertEquals("else.xhtml",exported.selectFirst("a")!!.attr("href"))
        assertEquals("hero",exported.selectFirst("[data-speaker]")!!.attr("data-speaker"))
    }

    @Test fun richReplacementHandlesCrossRunDeletionAndEmojiWithoutInvalidSurrogates(){
        val p=Jsoup.parse("<p>One <em>😀 word</em> and <b>more</b>.</p>").selectFirst("p")!!
        assertTrue(ReaderParagraphEdits.rewriteFormatted(p,"One 😀 word and more.","One 😃 sentence."))
        assertEquals("One 😃 sentence.",p.text())
        assertNotNull(p.selectFirst("em"));assertNotNull(p.selectFirst("b"))
        assertFalse(p.wholeText().contains('\uFFFD'))
        val original=p.outerHtml()
        assertFalse(ReaderParagraphEdits.rewriteFormatted(p,"Not matching source","Another edit"))
        assertEquals(original,p.outerHtml())
    }

    @Test fun chunksAlwaysPreserveExactNewTextAndOriginalCount(){
        for (replacement in listOf("Short.", "New first. New second.", "No punctuation in this replacement with many words", "汉字无空格", "A 😀 emoji.")) {
            val chunks=ReaderParagraphEdits.displayChunks(replacement,listOf("First sentence.","Second sentence.","Third sentence."))
            assertEquals(3,chunks.size)
            assertEquals(replacement,chunks.joinToString(""))
            assertTrue(chunks.none{it.isNotEmpty() && Character.isLowSurrogate(it.first())})
        }
        val edit=rule("OPS/part.xhtml",0,"Spoken text.","Visual text.").copy(applyToAudio=true)
        assertEquals("Spoken text.",PronunciationProcessor.applyReaderRules("Spoken text.",listOf(edit),7))
    }
}
