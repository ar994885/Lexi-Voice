package com.example.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.prefs.PreferencesRepository
import com.example.data.repo.BackupSyncRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReaderStrictBackupTest {
    @Test fun readerRestoreSkipsAmbiguousEditionsAndInvalidPositionKeepsLatest(){
        runBlocking{
            val context=ApplicationProvider.getApplicationContext<Context>()
            val db=Room.inMemoryDatabaseBuilder(context,LexiDatabase::class.java).allowMainThreadQueries().build()
            try{
                fun book(path:String,size:Long)=BookEntity(fileKey=path,folderKey="/books",isDirectPath=true,
                    title="Duplicate",author="Author",chapterCount=20,fileSizeBytes=size,currentChapterIndex=2,progressPercent=.1f)
                val a=db.bookDao().upsertBook(book("/books/a/Novel.epub",5000))
                val b=db.bookDao().upsertBook(book("/books/b/Novel.epub",6000))
                val repo=BackupSyncRepository(context,db,PreferencesRepository(context))
                fun progress(path:String,size:Long,percent:Double,chapter:Int)=JSONObject()
                    .put("fileKey",path).put("title","Duplicate").put("bookAuthor","Author").put("bookFileSize",size)
                    .put("progressPercent",percent).put("chapterIndex",chapter).put("sentenceIndex",0).put("scrollOffset",0)
                val arr=JSONArray()
                    .put(progress("/moved/Novel.epub",0,.9,18)) // ambiguous old backup, no guess
                    .put(progress("/moved/Novel.epub",5000,.6,12)) // unique identified edition
                    .put(progress("/moved/Novel.epub",5000,.2,4)) // duplicate older record cannot rewind
                    .put(progress("/books/b/Novel.epub",6000,1.5,99)) // impossible position
                val json=JSONObject().put("readingProgress",arr).toString()
                val summary=repo.importFromJsonString(json,strictBookIdentity=true)
                assertEquals(1,summary.restoredReadingPositions)
                assertEquals(2,summary.skippedReadingPositions)
                assertEquals(.6f,db.bookDao().getBookById(a)!!.progressPercent,0f)
                assertEquals(12,db.bookDao().getBookById(a)!!.currentChapterIndex)
                assertEquals(.1f,db.bookDao().getBookById(b)!!.progressPercent,0f)
                db.bookDao().updatePagedRatio(a,.2f)
                val within=JSONArray()
                    .put(progress("/books/a/Novel.epub",5000,.6,12).put("pagedRatio",.8))
                    .put(progress("/books/a/Novel.epub",5000,.6,12).put("pagedRatio",.4))
                val sameChapter=repo.importFromJsonString(JSONObject().put("readingProgress",within).toString(),strictBookIdentity=true)
                assertEquals(1,sameChapter.restoredReadingPositions)
                assertEquals(.8f,db.bookDao().getBookById(a)!!.pagedRatio,0f)
            }finally{db.close()}
        }
    }
}
