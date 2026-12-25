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
}
