package com.example.epub

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
class EpubImageGalleryTest {
    @Test fun archiveReferencesAndCollisionNamesAreSafe(){
        assertEquals("OEBPS/Images/a+b.png",EpubGalleryPaths.resolve("OEBPS/Text/c1.xhtml","../Images/a%2Bb.png?q=1#part"))
        assertEquals("OEBPS/Images/a b.png",EpubGalleryPaths.resolve("OEBPS/Text/c1.xhtml","../Images/a%20b.png"))
        assertEquals("cover.jpg",EpubGalleryPaths.resolve("OEBPS/Text/c1.xhtml","/cover.jpg"))
        assertNull(EpubGalleryPaths.resolve("c1.xhtml","../../private.png"))
        assertNull(EpubGalleryPaths.resolve("c1.xhtml","https://host/image.png"))
        assertNull(EpubGalleryPaths.resolve("c1.xhtml","data:image/png;base64,ABC"))
        val used=mutableSetOf("cover.jpg","cover (2).jpg")
        assertEquals("Cover (3).JPG",EpubGalleryPaths.uniqueName("one/Cover.JPG",used))
        assertEquals("Cover (4).JPG",EpubGalleryPaths.uniqueName("two/Cover.JPG",used))
        assertEquals("image/svg+xml",EpubGalleryPaths.mime("Image.SVG"))
        assertNull(EpubGalleryPaths.mime("font.ttf"))
    }
    @Test fun indexesOriginalAssetsAndAssociatesMergedChapterHrefs()=runBlocking{
        val context=ApplicationProvider.getApplicationContext<Context>()
        val file=File(context.cacheDir,"gallery-test.epub")
        val artwork=byteArrayOf(1,2,3,4,5,6)
        ZipOutputStream(file.outputStream()).use{zip->
            fun add(name:String,bytes:ByteArray){zip.putNextEntry(ZipEntry(name));zip.write(bytes);zip.closeEntry()}
            add("OPS/Images/a+b.png",artwork)
            add("OPS/Images/b.webp",byteArrayOf(7,8))
            add("cover.svg","<svg/>".toByteArray())
            add("OPS/Text/one.xhtml","<p><img src='../Images/a%2Bb.png'/></p>".toByteArray())
            add("OPS/Text/one-part.xhtml","<svg><image xlink:href='../Images/b.webp'/></svg>".toByteArray())
            add("OPS/Text/two.xhtml","<img src='../Images/a+b.png'><img src='https://bad.example/a.png'>".toByteArray())
            add("font.ttf",byteArrayOf(9))
        }
        val before=file.readBytes()
        val chapters=listOf(EpubChapterSummary(0,"One","OPS/Text/one.xhtml",listOf("OPS/Text/one.xhtml","OPS/Text/one-part.xhtml")),
            EpubChapterSummary(1,"Two","OPS/Text/two.xhtml"))
        EpubGallerySession.open(context,file.absolutePath,true)!!.use{session->
            val images=session.listImages()
            assertEquals(3,images.size)
            val result=session.associateChapters(images,chapters){_,_->}
            assertEquals(listOf(0,1),result.images.first{it.path.endsWith("a+b.png")}.chapters)
            assertEquals(listOf(0),result.images.first{it.path.endsWith("b.webp")}.chapters)
            assertTrue(result.images.first{it.path=="cover.svg"}.chapters.isEmpty())
            assertEquals(0,result.skippedDocuments)
        }
        assertArrayEquals(before,file.readBytes())
        file.delete()
        Unit
    }
}
