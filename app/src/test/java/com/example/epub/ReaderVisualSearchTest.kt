package com.example.epub

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.PronunciationRuleEntity
import com.example.data.db.PronunciationScope
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class ReaderVisualSearchTest {
    @Test fun searchFindsVisualEditsAtOriginalCoordinatesAndCancelsBetweenChapters(){
        val context=ApplicationProvider.getApplicationContext<Context>()
        val file=File(context.cacheDir,"reader-visual-search.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(path:String,text:String){zip.putNextEntry(ZipEntry(path));zip.write(text.toByteArray());zip.closeEntry()}
            add("A.xhtml","<html><body><p>Original dialogue.</p><p>Old name appears.</p></body></html>")
            add("B.xhtml","<html><body><p>Original dialogue.</p><p>Old name appears.</p></body></html>")
        }
        try {
            val chapters=listOf(EpubChapterSummary(0,"A","A.xhtml"),EpubChapterSummary(1,"B","B.xhtml"))
            val paragraph=PronunciationRuleEntity(id=1,findText="Original dialogue.",replaceWith="New speech.",scope=PronunciationScope.BOOK,
                bookId=7,kind="TERM",termScope="PARAGRAPH",chapterKey="A.xhtml",occurrenceIndex=0,applyToReaderText=true,applyToAudio=false)
            val term=PronunciationRuleEntity(id=2,findText="Old name",replaceWith="New title",scope=PronunciationScope.BOOK,
                bookId=7,kind="TERM",termScope="BOOK",applyToReaderText=true,applyToAudio=false)
            fun search(q:String, rules:List<PronunciationRuleEntity> = listOf(paragraph,term))=
                EpubParser.searchBookChapters(context,file.absolutePath,true,chapters,q,visualRules=rules,bookId=7)
            val original=search("Original dialogue",emptyList())
            assertEquals(2,original.size)
            assertEquals(1,search("Original dialogue").size)
            val changed=search("New speech").single()
            assertEquals(0,changed.chapterIndex)
            assertEquals(original.first().sentenceIndex,changed.sentenceIndex)
            assertEquals(2,search("New title").size)
            val word=PronunciationRuleEntity(id=3,findText="Old",replaceWith="Specific",scope=PronunciationScope.BOOK,
                bookId=7,kind="TERM",termScope="WORD",chapterKey="B.xhtml",sentenceIndex=1,startOffset=0,endOffset=3,
                applyToReaderText=true,applyToAudio=false)
            assertEquals(1,search("Specific",listOf(word)).single().chapterIndex)
            var checks=0
            val cancelled=EpubParser.searchBookChapters(context,file.absolutePath,true,chapters,"Original",
                shouldContinue={checks++==0})
            assertEquals(1,cancelled.size)
            // Audio paths do not need paragraph metadata; reader explicitly requests it.
            val background=EpubParser.loadChapterForWebView(context,file.absolutePath,true,0,"A.xhtml","A")
            val reader=EpubParser.loadChapterForWebView(context,file.absolutePath,true,0,"A.xhtml","A",enableParagraphEditing=true)
            assertTrue(background.paragraphs.none{it.editAnchor!=null})
            assertTrue(reader.paragraphs.any{it.editAnchor!=null})
            assertEquals(background.sentences,reader.sentences)
        }finally{file.delete()}
    }
}
