package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.webkit.WebResourceResponse
import com.example.data.prefs.readerBackgroundFileName
import com.example.data.prefs.readerBackgroundId
import com.example.epub.EpubParser
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import kotlin.math.max

/**
 * App-private, bounded derivatives only. The picked original is never modified.
 * The blur variants are prepared once off the UI thread, not filtered every
 * animation frame. No extra WebView or full-resolution original is retained.
 */
internal object ReaderBackgroundStore {
    private const val MAX_EDGE = 1600
    private const val PREFIX = "${EpubParser.ASSET_BASE_URL}__lexi_reader_background/"
    private fun directory(context: Context) = File(context.filesDir, "reader_backgrounds")

    fun importImage(context: Context, uri: Uri): String {
        val dir = directory(context)
        val preflight = com.example.export.StoragePreflight.preflightBackgroundImport(dir)
        if (preflight is com.example.export.PreflightVerdict.Insufficient) {
            throw com.example.export.LowStorageException(preflight.message)
        }
        val decoded = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                require(w > 0 && h > 0) { "Invalid image dimensions" }
                val scale = minOf(1f, MAX_EDGE.toFloat() / max(w,h))
                decoder.setTargetSize(max(1,(w*scale).toInt()),max(1,(h*scale).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,bounds) }
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Could not read image dimensions" }
            var sample = 1
            while (max(bounds.outWidth,bounds.outHeight).toLong() > MAX_EDGE.toLong()*sample) sample *= 2
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply { inSampleSize=sample })
            } ?: error("Could not decode image")
        }
        val token = UUID.randomUUID().toString().replace("-","")
        dir.mkdirs()
        val original=decoded
        try {
            // Downsample + filtered upscale creates progressively softened textures.
            // The largest decode is capped at MAX_EDGE; the temporary images are recycled.
            for (level in 0..3) {
                val divisor=when(level){0->1;1->6;2->14;else->28}
                val small=if(level==0) original else Bitmap.createScaledBitmap(original,
                    max(1,original.width/divisor),max(1,original.height/divisor),true)
                val image=if(level==0) original else Bitmap.createScaledBitmap(small,original.width,original.height,true)
                val temp=File(dir,"$token-$level.tmp")
                val dest=File(dir,"$token-$level.webp")
                try {
                    temp.outputStream().use { output ->
                        @Suppress("DEPRECATION")
                        check(image.compress(Bitmap.CompressFormat.WEBP,85,output)) { "Could not save background" }
                    }
                    check(temp.renameTo(dest)) { "Could not save background" }
                } finally {
                    temp.delete()
                    if (image!==original && image!==small) image.recycle()
                    if (small!==original) small.recycle()
                }
            }
            return token
        } catch(t: Throwable) {
            for(level in 0..3) File(dir,"$token-$level.webp").delete()
            if (com.example.export.StoragePreflight.isOutOfSpaceError(t)) {
                throw com.example.export.LowStorageException(
                    "Not enough storage space to finish saving the background image.",
                    t
                )
            }
            throw t
        } finally {
            original.recycle()
        }
    }

    fun pruneDerivatives(context: Context, selected: String, previous: String) {
        val groups=directory(context).listFiles().orEmpty().filter { it.isFile &&
            it.name.matches(Regex("[a-f0-9]{32}-[0-3]\\.webp")) }.groupBy { it.name.substringBefore('-') }
        val keep=groups.entries.sortedByDescending { (_,v)->v.maxOf { it.lastModified() } }
            .take(8).map { it.key }.toSet()+setOf(selected,previous)
        groups.filterKeys { it !in keep }.values.flatten().forEach { it.delete() }
    }

    fun libraryFile(context:Context,id:String,level:Int):File? {
        val valid=readerBackgroundId(id) ?: return null
        val name=readerBackgroundFileName("$valid-${level.coerceIn(0,3)}.webp",valid) ?: return null
        return File(directory(context),name).takeIf{it.isFile}
    }

    fun intercept(context: Context, url: String, selectedId: String): WebResourceResponse? {
        if (!url.startsWith(PREFIX)) return null
        val suffix=readerBackgroundFileName(url.removePrefix(PREFIX),selectedId)
            ?: return WebResourceResponse("text/plain","UTF-8",404,"Not found", emptyMap(), "".byteInputStream())
        val file=File(directory(context),suffix)
        if (!file.isFile) return WebResourceResponse("text/plain","UTF-8",404,"Not found",emptyMap(),"".byteInputStream())
        return WebResourceResponse("image/webp",null,200,"OK",
            mapOf("Cache-Control" to "private, max-age=86400"),FileInputStream(file))
    }
}
