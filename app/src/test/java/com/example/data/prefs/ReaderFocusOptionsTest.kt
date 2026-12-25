package com.example.data.prefs
import org.junit.Assert.*
import org.junit.Test

class ReaderFocusOptionsTest {
    @Test fun oldOptionsRemainUnchanged() {
        assertEquals(ReaderFocusOptions(),ReaderFocusOptions.decode(null))
        assertEquals(ReaderFocusOptions(),ReaderFocusOptions.decode("invalid"))
        assertEquals(ReaderAnnotationStyle.FILL,ReaderAnnotationStyle.fromStored("invalid"))
    }
    @Test fun optionsRoundTripAndBounds() {
        val saved=ReaderFocusOptions(true,true,8,ReaderAnnotationStyle.WAVY,"#90CAF9",ReaderLookup.DEVICE,
            true,ReaderRulerStyle.UNDERLINE,88,60,.3f)
        assertEquals(saved,ReaderFocusOptions.decode(saved.encode()))
        val bad=ReaderFocusOptions.decode("""{"speed":999,"annotationColor":"evil","rulerOpacity":-1,"rulerPosition":2}""")
        assertEquals(10,bad.scrollSpeed)
        assertEquals("#FFEB3B",bad.annotationColor)
        assertEquals(8,bad.rulerOpacity)
        assertEquals(.95f,bad.rulerPosition,0f)
    }
    @Test fun onlyDocumentAidsAffectReflow() {
        val base=ReaderSettings()
        val local=base.copy(focus=ReaderFocusOptions(scrollSpeed=9,ruler=true,lookup=ReaderLookup.DEVICE,annotationStyle=ReaderAnnotationStyle.STRIKE))
        assertEquals(base.forReaderDocument(),local.forReaderDocument())
        assertFalse(base.typographyDiffersFrom(local))
        assertTrue(base.typographyDiffersFrom(base.copy(focus=ReaderFocusOptions(bionic=true))))
        assertTrue(base.typographyDiffersFrom(base.copy(focus=ReaderFocusOptions(firstWord=true))))
    }
    @Test fun frameClockRetainsFractionWithoutHugeJump() {
        val integrator=ReaderAutoScrollIntegrator(1,1f)
        assertEquals(0,integrator.frame(0))
        var pixels=0
        for(i in 1..60) pixels+=integrator.frame(i*16_666_667L)
        assertTrue(pixels in 7..8)
        assertTrue(integrator.frame(10_000_000_000L)<=1)
    }
    @Test fun invalidDensityAndSlowFrameRemainSafe() {
        val integrator=ReaderAutoScrollIntegrator(100,Float.NaN)
        assertEquals(0,integrator.frame(10))
        assertTrue(integrator.frame(100_000_010L) in 0..4)
        assertEquals(0,integrator.frame(10))
    }
}
