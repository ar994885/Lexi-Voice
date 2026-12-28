package com.example.data.prefs

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderFontFilesTest {
    @get:Rule val tmp=TemporaryFolder()
    private fun bytes(signature:String,length:Int)=signature.toByteArray(Charsets.US_ASCII)+ByteArray(length-4)
    @Test fun woff2AndOtfAreDiscoveredAndNeverOverwriteSameName(){
        val dir=tmp.newFolder("fonts")
        val font=bytes("wOF2",48)
        val first=ReaderFontFiles.importFont(dir,"../../Novel.woff2",ByteArrayInputStream(font))
        val second=ReaderFontFiles.importFont(dir,"Novel.otf",ByteArrayInputStream(bytes("OTTO",12)))
        assertEquals("Novel",first);assertEquals("Novel (2)",second)
        assertEquals(setOf(first,second),ReaderFontFiles.names(dir).toSet())
        assertArrayEquals(font,ReaderFontFiles.find(dir,first)!!.readBytes())
        assertEquals("font/woff2",ReaderFontFiles.mime(ReaderFontFiles.find(dir,first)!!))
        assertEquals("font/otf",ReaderFontFiles.mime(ReaderFontFiles.find(dir,second)!!))
        File(dir,"private.txt").writeText("not font")
        assertNull(ReaderFontFiles.find(dir,"private.txt"))
        assertNull(ReaderFontFiles.find(dir,"../Novel"))
    }
    @Test fun invalidOrOversizeFontCannotLeavePartialFile(){
        val dir=tmp.newFolder("invalid")
        for(raw in listOf(bytes("BAD!",48),bytes("wOF2",10),byteArrayOf(1,2,3))){
            assertTrue(runCatching{ReaderFontFiles.importFont(dir,"invalid.ttf",ByteArrayInputStream(raw))}.isFailure)
            assertTrue(dir.listFiles()!!.isEmpty())
        }
        val tooBig=object:InputStream(){
            var at=0L
            val header="OTTO".toByteArray()
            override fun read():Int=if(at<33L*1024*1024) {val v=if(at<4)header[at.toInt()].toInt() else 0;at++;v} else -1
            override fun read(b:ByteArray,off:Int,len:Int):Int{
                val remaining=33L*1024*1024-at
                if(remaining<=0)return -1
                val n=minOf(remaining,len.toLong()).toInt()
                java.util.Arrays.fill(b,off,off+n,0.toByte())
                for(i in 0 until n){if(at+i<4)b[off+i]=header[(at+i).toInt()] else break}
                at+=n;return n
            }
        }
        assertTrue(runCatching{ReaderFontFiles.importFont(dir,"large.otf",tooBig)}.isFailure)
        assertTrue(dir.listFiles()!!.isEmpty())
    }
    @Test fun libraryTextureProjectionAndDocumentProjectionKeepSwitchIndependent(){
        val decor=ReaderThemeDecor(texture=ReaderPaperTexture.LINEN,textureOpacity=40)
        val enabled=decor.copy(applyBackgroundToLibrary=true)
        assertEquals(ReaderLibraryTexture(),decor.libraryTexture())
        assertEquals(ReaderLibraryTexture(true,ReaderPaperTexture.LINEN,40,"",0),enabled.libraryTexture())
        assertEquals(enabled,ReaderThemeDecor.decode(enabled.encode()))
        assertEquals(ReaderSettings(themeDecor=decor).forReaderDocument(),ReaderSettings(themeDecor=enabled).forReaderDocument())
    }

    @Test
    fun identicalFontBytesAreDeduplicatedBySha256_evenWithDifferentNames_whileDistinctBytesKeepSuffix() {
        val dir = tmp.newFolder("dedup_fonts")
        val fontA = ByteArray(64) { i ->
            when (i) {
                0 -> 0
                1 -> 1
                2 -> 0
                3 -> 0
                else -> (i * 7 + 3).toByte()
            }
        }
        val fontB = fontA.clone().also { it[20] = (it[20] + 1).toByte() }

        val first = ReaderFontFiles.importFont(dir, "ReadingSerif.ttf", ByteArrayInputStream(fontA))
        val dupSameName = ReaderFontFiles.importFont(dir, "ReadingSerif.ttf", ByteArrayInputStream(fontA))
        val dupOtherName = ReaderFontFiles.importFont(dir, "Renamed Serif Copy.ttf", ByteArrayInputStream(fontA))

        assertEquals("ReadingSerif", first)
        assertEquals("ReadingSerif", dupSameName)
        assertEquals("ReadingSerif", dupOtherName)
        assertEquals(listOf("ReadingSerif"), ReaderFontFiles.names(dir))
        assertEquals(1, dir.listFiles()!!.count { ReaderFontFiles.supported(it) })

        val distinctSameName = ReaderFontFiles.importFont(dir, "ReadingSerif.ttf", ByteArrayInputStream(fontB))
        assertEquals("ReadingSerif (2)", distinctSameName)
        assertEquals(setOf("ReadingSerif", "ReadingSerif (2)"), ReaderFontFiles.names(dir).toSet())
    }

    @Test
    fun legacyDuplicateFontsRemainUntouchedOnDiskDuringDedupImport() {
        val dir = tmp.newFolder("legacy_dedup")
        val fontA = bytes("OTTO", 32)
        val f1 = File(dir, "Classic.otf").apply { writeBytes(fontA) }
        val f2 = File(dir, "Classic (2).otf").apply { writeBytes(fontA) }

        val result = ReaderFontFiles.importFont(dir, "AnotherCopy.otf", ByteArrayInputStream(fontA))
        assertEquals("Classic", result)
        assertTrue(f1.exists())
        assertTrue(f2.exists())
        assertEquals(2, dir.listFiles()!!.count { ReaderFontFiles.supported(it) })
    }
}
