package com.example.manifest

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric regression test for C3: Android Files "Open with" EPUB intent filters.
 *
 * Verifies the merged manifest matches opaque `content://` EPUB URIs without requiring
 * a `.epub` path suffix when MIME is `application/epub+zip`, handles `file://` and
 * narrow `.epub` octet-stream fallbacks, and does NOT claim unrelated file types.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EpubOpenWithManifestTest {

    private fun resolvesMainActivity(intent: Intent): Boolean {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pm = context.packageManager
        val resolved = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        return resolved.any {
            it.activityInfo.packageName == context.packageName &&
                it.activityInfo.name.endsWith(".MainActivity")
        }
    }

    @Test
    fun matchesOpaqueContentUriWithEpubMimeType() {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.android.providers.downloads.documents/document/12345"),
                "application/epub+zip"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue(
            "Opaque content:// URI with application/epub+zip must resolve to MainActivity",
            resolvesMainActivity(intent)
        )
    }

    @Test
    fun matchesFileUriWithEpubMimeType() {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("file:///sdcard/Download/novel.epub"),
                "application/epub+zip"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue(
            "file:// URI with application/epub+zip must resolve to MainActivity",
            resolvesMainActivity(intent)
        )
    }

    @Test
    fun matchesContentOctetStreamWithEpubExtension() {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.example.provider/doc/mybook.epub"),
                "application/octet-stream"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue(
            "content:// octet-stream URI with .epub extension must resolve to MainActivity",
            resolvesMainActivity(intent)
        )
    }

    @Test
    fun matchesFileUriWithExtensionOnly() {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            data = Uri.parse("file:///sdcard/Download/mybook.epub")
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertTrue(
            "file:// URI ending in .epub without MIME must resolve to MainActivity",
            resolvesMainActivity(intent)
        )
    }

    @Test
    fun matchesSupportedDocumentTypesWithOpaqueUris() {
        listOf("text/plain", "application/x-fictionbook+xml", "application/x-mobipocket-ebook").forEach { type ->
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse("content://com.example.provider/document/12345"), type)
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            assertTrue("Expected open-with for $type", resolvesMainActivity(intent))
        }
        listOf("txt", "fb2", "mobi").forEach { extension ->
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse("content://com.example.provider/doc/book.$extension"), "application/octet-stream")
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            assertTrue("Expected extension fallback for $extension", resolvesMainActivity(intent))
        }
    }

    @Test
    fun doesNotMatchAudioZipOrGenericOctetStream() {
        val mp3Intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.android.providers.media.documents/document/song.mp3"),
                "audio/mpeg"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertFalse("MP3 audio intent must not match", resolvesMainActivity(mp3Intent))

        val zipIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.android.providers.downloads.documents/document/archive.zip"),
                "application/zip"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertFalse("ZIP archive intent must not match", resolvesMainActivity(zipIntent))

        val binIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                Uri.parse("content://com.example.provider/doc/file.bin"),
                "application/octet-stream"
            )
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        assertFalse(
            "Generic application/octet-stream (.bin) must NOT match MainActivity",
            resolvesMainActivity(binIntent)
        )
    }
}
