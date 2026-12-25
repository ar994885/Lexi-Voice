package com.example.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BookmarkStyleMigrationTest {
    @Test fun additiveMigrationPreservesAllLegacyBookmarkFields() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val helper=FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object: SupportSQLiteOpenHelper.Callback(14) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE bookmarks (id INTEGER PRIMARY KEY, bookId INTEGER NOT NULL, chapterIndex INTEGER NOT NULL, sentenceIndex INTEGER NOT NULL, selectedText TEXT NOT NULL, note TEXT NOT NULL, colorHex TEXT NOT NULL, type TEXT NOT NULL, createdAt INTEGER NOT NULL, startOffset INTEGER NOT NULL, endOffset INTEGER NOT NULL, noteImage TEXT NOT NULL, highlightAll INTEGER NOT NULL)")
                        db.execSQL("INSERT INTO bookmarks VALUES (7,42,4,9,'word','my note','#90CAF9','HIGHLIGHT',123,2,6,'image-data',1)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                }).build())
        try {
            val db=helper.writableDatabase
            LexiDatabase.MIGRATION_14_15.migrate(db)
            db.query("SELECT * FROM bookmarks WHERE id=7").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(42,c.getInt(c.getColumnIndexOrThrow("bookId")))
                assertEquals(4,c.getInt(c.getColumnIndexOrThrow("chapterIndex")))
                assertEquals(9,c.getInt(c.getColumnIndexOrThrow("sentenceIndex")))
                assertEquals("word",c.getString(c.getColumnIndexOrThrow("selectedText")))
                assertEquals("my note",c.getString(c.getColumnIndexOrThrow("note")))
                assertEquals("#90CAF9",c.getString(c.getColumnIndexOrThrow("colorHex")))
                assertEquals("image-data",c.getString(c.getColumnIndexOrThrow("noteImage")))
                assertEquals(2,c.getInt(c.getColumnIndexOrThrow("startOffset")))
                assertEquals(6,c.getInt(c.getColumnIndexOrThrow("endOffset")))
                assertEquals(1,c.getInt(c.getColumnIndexOrThrow("highlightAll")))
                assertEquals("FILL",c.getString(c.getColumnIndexOrThrow("highlightStyle")))
            }
        } finally { helper.close() }
    }
}
