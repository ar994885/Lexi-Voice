package com.example.data.prefs

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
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
            val digest = MessageDigest.getInstance("SHA-256").apply { update(header) }
            var total=4L
            try {
                temp.outputStream().use{out->
                    out.write(header)
                    val buffer=ByteArray(16*1024)
                    while(true){
                        val n=input.read(buffer)
                        if(n<0)break
                        if(n==0)continue
                        total+=n
                        require(total<=MAX_BYTES){"Font exceeds the 32 MiB limit"}
                        digest.update(buffer,0,n)
                        out.write(buffer,0,n)
                    }
                    out.flush()
                }
            } catch (t: Throwable) {
                if (com.example.export.StoragePreflight.isOutOfSpaceError(t)) {
                    throw com.example.export.LowStorageException(
                        "Not enough storage space to finish importing this font.",
                        t
                    )
                }
                throw t
            }
            require(total>=if(type=="woff2")48L else 12L){"Incomplete font file"}
            val importedHash = digest.digest()
            val existingMatch = directory.listFiles().orEmpty()
                .filter(::supported)
                .sortedWith(compareBy<File>({ it.nameWithoutExtension.length }, { it.name }))
                .firstOrNull { candidate ->
                    candidate.length() == total &&
                        sha256File(candidate)?.let { MessageDigest.isEqual(importedHash, it) } == true
                }
            if (existingMatch != null) {
                return existingMatch.nameWithoutExtension
            }
            val used=names(directory).map{it.lowercase(Locale.ROOT)}.toHashSet()
            var chosen=base
            var suffix=2
            while(chosen.lowercase(Locale.ROOT) in used || File(directory,"$chosen.$type").exists()) chosen="$base (${suffix++})"
            check(temp.renameTo(File(directory,"$chosen.$type"))){"Could not save font"}
            return chosen
        }finally{temp.delete()}
    }

    private fun sha256File(file: File): ByteArray? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n > 0) digest.update(buffer, 0, n)
            }
        }
        digest.digest()
    }.getOrNull()

    enum class PagedCondenseSupport {
        SUPPORTED,
        UNSUPPORTED_STATIC,
        UNKNOWN_EXTERNAL
    }

    /**
     * Checks whether the current reader font supports Paged-mode native `font-stretch` (`wdth` axis).
     * Bundled fonts (Literata, Plus Jakarta Sans, JetBrains Mono, Atkinson Hyperlegible) are verified static.
     */
    fun pagedCondenseSupport(
        customFontsDir: File?,
        settings: com.example.data.prefs.ReaderSettings
    ): PagedCondenseSupport = when (settings.fontFamily) {
        ReaderFontFamily.SERIF,
        ReaderFontFamily.SANS_SERIF,
        ReaderFontFamily.MONOSPACE,
        ReaderFontFamily.DYSLEXIA -> PagedCondenseSupport.UNSUPPORTED_STATIC
        ReaderFontFamily.ORIGINAL ->
            if (settings.usePublisherStyling) PagedCondenseSupport.UNKNOWN_EXTERNAL
            else PagedCondenseSupport.UNSUPPORTED_STATIC
        ReaderFontFamily.CUSTOM -> {
            val file = if (customFontsDir != null && settings.customFontName.isNotBlank()) {
                find(customFontsDir, settings.customFontName)
            } else null
            when {
                file == null -> PagedCondenseSupport.UNSUPPORTED_STATIC
                file.extension.lowercase(Locale.ROOT) == "woff2" -> PagedCondenseSupport.UNKNOWN_EXTERNAL
                hasWidthAxis(file) -> PagedCondenseSupport.SUPPORTED
                else -> PagedCondenseSupport.UNSUPPORTED_STATIC
            }
        }
    }

    /** Inspects only the SFNT table directory and `fvar` axis records to check for a `wdth` axis. */
    fun hasWidthAxis(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() < 12L) return@runCatching false
        java.io.RandomAccessFile(file, "r").use { raf ->
            val header = ByteArray(12)
            raf.readFully(header)
            val sfnt = readU32(header, 0)
            if (!isSfntTag(sfnt)) return@use false
            val numTables = readU16(header, 4)
            if (numTables <= 0 || numTables > 1024) return@use false
            val dirLen = numTables * 16
            if (12L + dirLen > raf.length()) return@use false
            val dir = ByteArray(dirLen)
            raf.readFully(dir)
            val fvar = findFvarEntry(dir, numTables, raf.length()) ?: return@use false
            val (offset, length) = fvar
            val readLen = length.coerceAtMost(4096)
            val buf = ByteArray(readLen)
            raf.seek(offset.toLong())
            raf.readFully(buf)
            fvarHasWidthAxis(buf)
        }
    }.getOrDefault(false)

    /** Pure byte-array variant for unit tests. */
    fun hasWidthAxis(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val sfnt = readU32(bytes, 0)
        if (!isSfntTag(sfnt)) return false
        val numTables = readU16(bytes, 4)
        if (numTables <= 0 || numTables > 1024) return false
        val dirEnd = 12 + numTables * 16
        if (dirEnd > bytes.size) return false
        val dir = bytes.copyOfRange(12, dirEnd)
        val fvar = findFvarEntry(dir, numTables, bytes.size.toLong()) ?: return false
        val (offset, length) = fvar
        if (offset < 0 || offset + length > bytes.size) return false
        return fvarHasWidthAxis(bytes.copyOfRange(offset, offset + length.coerceAtMost(4096)))
    }

    private fun isSfntTag(sfnt: Long): Boolean =
        sfnt == 0x00010000L || sfnt == 0x74727565L || sfnt == 0x4F54544FL // \0\1\0\0, 'true', 'OTTO'

    private fun findFvarEntry(dir: ByteArray, numTables: Int, totalLen: Long): Pair<Int, Int>? {
        for (i in 0 until numTables) {
            val base = i * 16
            if (dir[base] == 'f'.code.toByte() &&
                dir[base + 1] == 'v'.code.toByte() &&
                dir[base + 2] == 'a'.code.toByte() &&
                dir[base + 3] == 'r'.code.toByte()
            ) {
                val offset = readU32(dir, base + 8)
                val length = readU32(dir, base + 12)
                if (length >= 16 && offset >= 12 && offset + length <= totalLen && offset <= Int.MAX_VALUE && length <= Int.MAX_VALUE) {
                    return offset.toInt() to length.toInt()
                }
                return null
            }
        }
        return null
    }

    private fun fvarHasWidthAxis(fvar: ByteArray): Boolean {
        if (fvar.size < 16) return false
        val axesArrayOffset = readU16(fvar, 4)
        val axisCount = readU16(fvar, 8)
        val axisSize = readU16(fvar, 10)
        if (axisSize < 4 || axisCount <= 0 || axisCount > 64) return false
        for (i in 0 until axisCount) {
            val off = axesArrayOffset + i * axisSize
            if (off < 0 || off + 4 > fvar.size) break
            if (fvar[off] == 'w'.code.toByte() &&
                fvar[off + 1] == 'd'.code.toByte() &&
                fvar[off + 2] == 't'.code.toByte() &&
                fvar[off + 3] == 'h'.code.toByte()
            ) {
                return true
            }
        }
        return false
    }

    private fun readU16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun readU32(data: ByteArray, offset: Int): Long =
        ((data[offset].toLong() and 0xFF) shl 24) or
            ((data[offset + 1].toLong() and 0xFF) shl 16) or
            ((data[offset + 2].toLong() and 0xFF) shl 8) or
            (data[offset + 3].toLong() and 0xFF)
}
