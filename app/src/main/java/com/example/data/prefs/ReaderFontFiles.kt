package com.example.data.prefs

import java.io.File
import java.io.InputStream
import java.util.Locale

/** App-private WebView font files: bounded imports and no overwrite/path traversal. */
internal object ReaderFontFiles {
    private const val MAX_BYTES=32L*1024L*1024L
    fun supported(file:File)=file.isFile && file.extension.lowercase(Locale.ROOT) in setOf("ttf","otf","woff2")
    fun names(directory:File)=directory.listFiles().orEmpty().filter(::supported).map{it.nameWithoutExtension}.distinct().sorted()
    fun find(directory:File,name:String):File?=directory.listFiles().orEmpty().filter(::supported)
        .sortedBy{it.name}.firstOrNull{it.name==name || it.nameWithoutExtension==name}
    fun mime(file:File)=when(file.extension.lowercase(Locale.ROOT)){"woff2"->"font/woff2";"otf"->"font/otf";else->"font/ttf"}

    @Synchronized
    fun importFont(directory:File,displayName:String?,input:InputStream):String {
        check(directory.exists() || directory.mkdirs()){"Could not create font folder"}
        val temp=File.createTempFile("font-",".tmp",directory)
        try {
            val header=ByteArray(4)
            var read=0
            while(read<header.size){
                val n=input.read(header,read,header.size-read)
                if(n<=0)break
                read+=n
            }
            require(read==4){"Incomplete font file"}
            val type=when {
                header.contentEquals(byteArrayOf(0,1,0,0)) || String(header,Charsets.US_ASCII)=="true" -> "ttf"
                String(header,Charsets.US_ASCII)=="OTTO" -> "otf"
                String(header,Charsets.US_ASCII)=="wOF2" -> "woff2"
                else -> throw IllegalArgumentException("Choose a valid TTF, OTF or WOFF2 font")
            }
            val base=displayName.orEmpty().replace('\\','/').substringAfterLast('/').substringBeforeLast('.')
                .replace(Regex("[^\\p{L}\\p{N} ._()-]"),"_").trim(' ','.').take(100).ifBlank{"Custom font"}
            var total=4L
            temp.outputStream().use{out->
                out.write(header)
                val buffer=ByteArray(16*1024)
                while(true){
                    val n=input.read(buffer)
                    if(n<0)break
                    if(n==0)continue
                    total+=n
                    require(total<=MAX_BYTES){"Font exceeds the 32 MiB limit"}
                    out.write(buffer,0,n)
                }
            }
            require(total>=if(type=="woff2")48L else 12L){"Incomplete font file"}
            val used=names(directory).map{it.lowercase(Locale.ROOT)}.toHashSet()
            var chosen=base
            var suffix=2
            while(chosen.lowercase(Locale.ROOT) in used || File(directory,"$chosen.$type").exists()) chosen="$base (${suffix++})"
            check(temp.renameTo(File(directory,"$chosen.$type"))){"Could not save font"}
            return chosen
        }finally{temp.delete()}
    }
}
