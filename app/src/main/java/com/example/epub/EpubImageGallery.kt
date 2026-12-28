package com.example.epub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

internal data class EpubGalleryImage(val path:String,val mime:String,val size:Long,val chapters:List<Int> = emptyList()) {
    val name:String get()=path.substringAfterLast('/')
}
internal data class GalleryExportResult(val exported:Int,val failed:Int)
internal data class GalleryIndexResult(val images:List<EpubGalleryImage>,val skippedDocuments:Int)

/** Archive-relative URLs only. No network, data URLs, or traversal above the archive. */
internal object EpubGalleryPaths {
    fun resolve(chapterPath:String, reference:String):String? {
        val raw=reference.trim().substringBefore('#').substringBefore('?')
        if(raw.isBlank() || raw.startsWith("//") || raw.matches(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")))return null
        val decoded=runCatching{URLDecoder.decode(raw.replace("+","%2B"),StandardCharsets.UTF_8.name())}.getOrNull()?:return null
        if(decoded.contains('\u0000') || decoded.startsWith("//") || decoded.matches(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")))return null
        val relative=decoded.replace('\\','/')
        val joined=if(relative.startsWith('/'))relative.trimStart('/') else chapterPath.substringBeforeLast('/',"").let{if(it.isBlank())relative else "$it/$relative"}
        val parts=ArrayDeque<String>()
        for(p in joined.split('/'))when(p){
            "", "."->Unit
            ".."->if(parts.isEmpty())return null else parts.removeLast()
            else->parts.addLast(p)
        }
        return parts.joinToString("/").takeIf{it.isNotBlank()}
    }
    fun mime(path:String):String?=when(path.substringAfterLast('.',"").lowercase(Locale.ROOT)){
        "jpg","jpeg"->"image/jpeg";"png"->"image/png";"gif"->"image/gif";"webp"->"image/webp"
        "svg"->"image/svg+xml";"bmp"->"image/bmp";"avif"->"image/avif";"heic","heif"->"image/heif"
        else->null
    }
    fun uniqueName(path:String, used:MutableSet<String>):String {
        val raw=path.substringAfterLast('/').replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"),"_").trim().trim('.')
        val ext=raw.substringAfterLast('.',"").take(12)
        val stem=(if(ext.isNotBlank())raw.substringBeforeLast('.') else raw).take(100).ifBlank{"image"}
        var n=1
        while(true){
            val name=stem+(if(n==1)"" else " ($n)")+(if(ext.isBlank())"" else ".$ext")
            if(used.add(name.lowercase(Locale.ROOT)))return name
            n++
        }
    }
}

/** One open ZIP per drawer session, no full EPUB copy per visible thumbnail. */
internal class EpubGallerySession private constructor(private val zip:ZipFile,private val temporary:File?):Closeable {
    private val cache=object:LruCache<String,Bitmap>(8*1024*1024){
        override fun sizeOf(key:String,value:Bitmap):Int=value.byteCount
    }
    private val decoders=Semaphore(2)
    @Volatile private var closed=false
    fun listImages():List<EpubGalleryImage>{
        val result=linkedMapOf<String,EpubGalleryImage>()
        val entries=zip.entries()
        while(entries.hasMoreElements()){
            val e=entries.nextElement()
            if(e.isDirectory || e.name.startsWith("/") || e.name.split('/','\\').any{it==".."})continue
            val mime=EpubGalleryPaths.mime(e.name)?:continue
            result.putIfAbsent(e.name,EpubGalleryImage(e.name,mime,e.size))
        }
        return result.values.toList()
    }
    suspend fun associateChapters(images:List<EpubGalleryImage>,chapters:List<EpubChapterSummary>,
        progress:suspend(Int,Int)->Unit):GalleryIndexResult=withContext(Dispatchers.IO){
        if(images.isEmpty())return@withContext GalleryIndexResult(emptyList(),0)
        val exact=images.associateBy{it.path}
        val folded=images.groupBy{it.path.lowercase(Locale.ROOT)}
        val refs=HashMap<String,LinkedHashSet<Int>>()
        var skipped=0
        for((ordinal,chapter) in chapters.withIndex()){
            coroutineContext.ensureActive()
            for(href in chapter.allHrefs){
                coroutineContext.ensureActive()
                val entry=zip.getEntry(href)
                if(entry==null || entry.size>4*1024*1024){skipped++;continue}
                val source=runCatching{
                    zip.getInputStream(entry).use{input->
                        val out=ByteArrayOutputStream()
                        val buffer=ByteArray(8192)
                        while(true){
                            val n=input.read(buffer)
                            if(n<0)break
                            if(out.size()+n>4*1024*1024)error("Chapter exceeds gallery scan limit")
                            out.write(buffer,0,n)
                        }
                        out.toString("UTF-8")
                    }
                }.getOrNull()
                if(source==null){skipped++;continue}
                if(!source.contains("<img",true) && !source.contains("<image",true) && !source.contains("<source",true) && !source.contains("<object",true))continue
                val doc=Jsoup.parse(source)
                for(node in doc.select("img,source,image,object")){
                    val locations=buildList{
                        for(attr in listOf("src","href","xlink:href","data"))if(node.hasAttr(attr))add(node.attr(attr))
                        if(node.hasAttr("srcset"))node.attr("srcset").split(',').forEach{add(it.trim().substringBefore(' '))}
                    }
                    for(ref in locations){
                        val path=EpubGalleryPaths.resolve(href,ref)?:continue
                        val asset=exact[path] ?: folded[path.lowercase(Locale.ROOT)]?.singleOrNull() ?: continue
                        refs.getOrPut(asset.path){linkedSetOf()}.add(chapter.index)
                    }
                }
            }
            if((ordinal+1)%32==0 || ordinal==chapters.lastIndex)progress(ordinal+1,chapters.size)
        }
        GalleryIndexResult(images.map{it.copy(chapters=refs[it.path]?.toList().orEmpty())},skipped)
    }
    suspend fun preview(image:EpubGalleryImage,maxEdge:Int=320):Bitmap?=withContext(Dispatchers.IO){
        if(image.mime=="image/svg+xml" || closed)return@withContext null
        val edge=maxEdge.coerceIn(160,1080)
        val key="${image.path}@$edge"
        if(edge<=320)cache.get(key)?.let{return@withContext it}
        decoders.withPermit {
            coroutineContext.ensureActive()
            if(closed)return@withPermit null
            val bitmap=try {
                val entry=zip.getEntry(image.path)?:return@withPermit null
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                zip.getInputStream(entry).use{BitmapFactory.decodeStream(it,null,bounds)}
                if(bounds.outWidth<=0||bounds.outHeight<=0)return@withPermit null
                var sample=1
                while(maxOf(bounds.outWidth,bounds.outHeight).toLong()>edge.toLong()*sample)sample*=2
                zip.getInputStream(entry).use{BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=sample})}
            }catch(_:OutOfMemoryError){null}catch(_:Exception){null}
            if(bitmap!=null && edge<=320 && !closed)cache.put(key,bitmap)
            bitmap
        }
    }
    /** Original bytes only. SAF grants a chosen directory; no broad storage or overwrites. */
    suspend fun export(context:Context,destination:Uri,images:List<EpubGalleryImage>,
        progress:suspend(Int,Int)->Unit):GalleryExportResult=withContext(Dispatchers.IO){
        val totalKnownBytes = images.fold(0L) { acc, img ->
            val sz = zip.getEntry(img.path)?.size?.takeIf { it > 0L } ?: 0L
            com.example.export.StoragePreflight.addSafe(acc, sz)
        }
        val preflight = com.example.export.StoragePreflight.preflightImageGalleryExport(
            destinationUri = destination,
            context = context,
            totalKnownBytes = totalKnownBytes
        )
        if (preflight is com.example.export.PreflightVerdict.Insufficient) {
            error(preflight.message)
        }
        val folder=DocumentFile.fromTreeUri(context,destination)?:error("Folder no longer available")
        require(folder.isDirectory && folder.canWrite()){ "Cannot write to selected folder" }
        val used=folder.listFiles().mapNotNull{it.name?.lowercase(Locale.ROOT)}.toMutableSet()
        var done=0;var failed=0
        for((index,image) in images.withIndex()){
            coroutineContext.ensureActive()
            var created:DocumentFile?=null
            try{
                val entry=zip.getEntry(image.path)?:error("Image missing")
                val limit=256L*1024L*1024L
                require(entry.size<=limit){"Image exceeds 256 MB safety limit"}
                val name=EpubGalleryPaths.uniqueName(image.path,used)
                val target=folder.createFile(image.mime,name)?:error("Could not create image document")
                created=target
                context.contentResolver.openOutputStream(target.uri,"w")?.use{out->
                    zip.getInputStream(entry).use{input->
                        val buffer=ByteArray(64*1024);var count=0L
                        while(true){
                            coroutineContext.ensureActive()
                            val n=input.read(buffer)
                            if(n<0)break
                            count+=n;check(count<=limit){"Image exceeds safety limit"}
                            out.write(buffer,0,n)
                        }
                        check(entry.size<0||count==entry.size){"Image truncated"}
                    }
                }?:error("Could not open output")
                done++
            }catch(c:CancellationException){runCatching{created?.delete()};throw c}
            catch(e:Exception){
                runCatching{created?.delete()}
                failed++
                if (com.example.export.StoragePreflight.isOutOfSpaceError(e)) {
                    failed += (images.size - index - 1).coerceAtLeast(0)
                    break
                }
            }
            if((index+1)%4==0 || index==images.lastIndex)progress(index+1,images.size)
        }
        GalleryExportResult(done,failed)
    }
    override fun close(){
        closed=true
        cache.evictAll()
        runCatching{zip.close()}
        temporary?.delete()
    }
    companion object{
        fun open(context:Context,fileKey:String,isDirectPath:Boolean):EpubGallerySession?=
            EpubParser.openReadableZip(context,fileKey,isDirectPath)?.let{(zip,temp)->EpubGallerySession(zip,temp)}
    }
}
