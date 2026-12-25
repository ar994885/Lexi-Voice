package com.example.data.prefs

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.BookEntity
import com.example.data.db.LexiDatabase
import com.example.data.repo.BackupSyncRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ParagraphBackupTest {
    @Test fun anchoredParagraphImportPreservesLocalEditsAndCannotBecomeSpeechRule()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(context,LexiDatabase::class.java).allowMainThreadQueries().build()
        try {
            db.bookDao().upsertPreservingProgress(listOf(
                BookEntity(fileKey="/books/a.epub",folderKey="/books",isDirectPath=true,title="Example",author="Author",fileSizeBytes=1200),
                BookEntity(fileKey="/books/b.epub",folderKey="/books",isDirectPath=true,title="Example",author="Author",fileSizeBytes=1200)))
            val repo=BackupSyncRepository(context,db,PreferencesRepository(context))
            fun entry(path:String, replacement:String, ordinal:Int)=JSONObject().put("bookFileKey",path)
                .put("bookTitle","Example").put("bookAuthor","Author").put("bookFileSize",1200L)
                .put("findText","Same paragraph.").put("replaceWith",replacement)
                .put("scope","BOOK").put("kind","TERM").put("termScope","PARAGRAPH")
                .put("chapterKey","OPS/c1.xhtml").put("occurrenceIndex",ordinal)
                .put("applyToAudio",true).put("applyToReaderText",false)
            fun backup(vararg rules:JSONObject)=JSONObject().put("pronunciationRules",JSONArray(rules.toList())).toString()
            assertEquals(1,repo.importFromJsonString(backup(entry("/books/a.epub","Local",0))).addedRules)
            val result=repo.importFromJsonString(backup(entry("/books/a.epub","Conflict",0),
                entry("/books/a.epub","Second",1),entry("/moved/ambiguous.epub","Ambiguous",2)))
            assertEquals(1,result.addedRules)
            assertEquals(1,result.skippedRules)
            assertEquals(1,result.skippedBookRules)
            val rows=db.pronunciationRuleDao().getAllRulesOnce()
            assertEquals(setOf("Local","Second"),rows.map{it.replaceWith}.toSet())
            assertTrue(rows.none{it.applyToAudio})
            assertTrue(rows.all{it.applyToReaderText})
            val again=repo.importFromJsonString(repo.exportToJsonString())
            assertEquals(0,again.addedRules)
            assertEquals(2,again.skippedRules)
        } finally { db.close() }
        Unit
    }

    @Test fun rangeBackupPreservesDistinctLocationsAndLiteralReplacement()=runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(context,LexiDatabase::class.java).allowMainThreadQueries().build()
        try {
            db.bookDao().upsertPreservingProgress(listOf(BookEntity(fileKey="/books/a.epub",folderKey="/books",
                isDirectPath=true,title="Example",author="Author",fileSizeBytes=1200)))
            val repo=BackupSyncRepository(context,db,PreferencesRepository(context))
            fun entry(start:Int,end:Int,replacement:String)=JSONObject().put("bookFileKey","/books/a.epub")
                .put("bookTitle","Example").put("bookAuthor","Author").put("bookFileSize",1200L)
                .put("findText","Jade and Jade.").put("replaceWith",replacement).put("scope","BOOK")
                .put("kind","TERM").put("termScope","RANGE").put("chapterKey","OPS/c1.xhtml")
                .put("occurrenceIndex",0).put("startOffset",start).put("endOffset",end)
                .put("applyToAudio",true).put("applyToReaderText",false)
            fun backup(vararg rows:JSONObject)=JSONObject().put("pronunciationRules",JSONArray(rows.toList())).toString()
            assertEquals(2,repo.importFromJsonString(backup(entry(0,4," Gold "),entry(9,13,"Silver"))).addedRules)
            assertEquals(0,repo.importFromJsonString(backup(entry(1,4,"overlap"))).addedRules)
            val rows=db.pronunciationRuleDao().getAllRulesOnce()
            assertEquals(setOf(" Gold ","Silver"),rows.map{it.replaceWith}.toSet())
            assertTrue(rows.none{it.applyToAudio})
            assertTrue(rows.all{it.applyToReaderText})
            assertEquals(0,repo.importFromJsonString(repo.exportToJsonString()).addedRules)
        } finally { db.close() }
        Unit
    }
}
