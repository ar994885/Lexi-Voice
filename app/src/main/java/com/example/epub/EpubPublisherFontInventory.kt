package com.example.epub

import com.example.data.prefs.cleanPublisherFamily
import com.example.data.prefs.publisherFamilyKey
import org.jsoup.Jsoup
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

data class EpubPublisherFontInventory(
    val families: List<String> = emptyList(),
    val limited: Boolean = false,
    val unavailable: Boolean = false
)

/**
 * A bounded, on-demand inventory of declared primary font families. CSS selectors and
 * source font files are not copied into settings, and no chapter text is retained.
 * Handles CSS comments, strings, comma stacks, nested declarations and inline styles.
 * CSS variable/shorthand families are not guessed. Only the active chapter's
 * inline declarations are read, plus the EPUB's own stylesheet files.
 */
internal object EpubPublisherFontScanner {
    private const val MAX_CSS_BYTES=2*1024*1024
    private const val MAX_INLINE_BYTES=1024*1024
    private const val MAX_STYLESHEETS=128
    private const val MAX_INLINE_FILES=4
    private const val MAX_FAMILIES=48

    fun primaryFamily(raw:String):String? {
        val value=raw.trim().replace(Regex("\\s*!important\\s*$",RegexOption.IGNORE_CASE),"").trim()
        if(value.isEmpty())return null
        var quote:Char?=null
        var end=value.length
        for(i in value.indices){
            val c=value[i]
            if(c=='\\')return null // CSS escape decoding is deliberately not guessed.
            if(quote!=null){if(c==quote)quote=null;continue}
            if(c=='\''||c=='"'){quote=c;continue}
            if(c==','){end=i;break}
            if(c=='('||c==')')return null
        }
        if(quote!=null)return null
        val primary=value.substring(0,end).trim()
        val unquoted=if(primary.length>=2 && (primary.first()=='\''||primary.first()=='"') && primary.last()==primary.first())
            primary.substring(1,primary.length-1)else primary
        return cleanPublisherFamily(unquoted)
    }

    /** Lexical declaration scan; no regex over huge nested CSS or selectors from untrusted files. */
    fun families(css:String):List<String>{
        val result=linkedMapOf<String,String>()
        var i=0
        fun skipComment(at:Int):Int{
            val end=css.indexOf("*/",at+2)
            return if(end<0)css.length else end+2
        }
        fun skipString(at:Int):Int{
            val q=css[at]
            var j=at+1
            while(j<css.length){
                if(css[j]=='\\'){j+=2;continue}
                if(css[j]==q)return j+1
                j++
            }
            return css.length
        }
        fun isName(c:Char)=c.isLetterOrDigit()||c=='_'||c=='-'
        while(i<css.length && result.size<MAX_FAMILIES){
            val c=css[i]
            if(c=='/'&&i+1<css.length&&css[i+1]=='*'){i=skipComment(i);continue}
            if(c=='\''||c=='"'){i=skipString(i);continue}
            if(css.regionMatches(i,"font-family",0,11,ignoreCase=true) &&
                (i==0||!isName(css[i-1])) && (i+11>=css.length||!isName(css[i+11]))){
                var j=i+11
                while(j<css.length&&css[j].isWhitespace())j++
                if(j<css.length&&css[j]==':'){
                    val start=++j
                    var parens=0
                    while(j<css.length){
                        val x=css[j]
                        if(x=='\''||x=='"'){j=skipString(j);continue}
                        if(x=='/'&&j+1<css.length&&css[j+1]=='*'){j=skipComment(j);continue}
                        if(x=='(')parens++ else if(x==')')parens--
                        if(parens==0&&(x==';'||x=='}'||x=='{'))break
                        j++
                    }
                    // Limit individual declaration size to prevent abusive font names.
                    if(j-start<=1024){
                        val raw=css.substring(start,j).replace(Regex("/\\*[^*]*\\*+(?:[^/*][^*]*\\*+)*/")," ")
                        primaryFamily(raw)?.let{result.putIfAbsent(publisherFamilyKey(it),it)}
                    }
                    i=j+1
                    continue
                }
            }
            i++
        }
        return result.values.toList()
    }

    fun scan(zip:ZipFile, currentHrefs:List<String>, shouldContinue:()->Boolean={true}):EpubPublisherFontInventory {
        val result=linkedMapOf<String,String>()
        var limited=false
        var cssRemaining=MAX_CSS_BYTES
        var inlineRemaining=MAX_INLINE_BYTES
        var cssCount=0
        fun add(text:String){
            for(name in families(text)){
                if(result.size>=MAX_FAMILIES && publisherFamilyKey(name) !in result){limited=true;break}
                result.putIfAbsent(publisherFamilyKey(name),name)
            }
        }
        fun bounded(entry:ZipEntry, remaining:Int):String? {
            if(remaining<=0 || entry.size>remaining){limited=true;return null}
            val bytes=zip.getInputStream(entry).use{input->
                val out=java.io.ByteArrayOutputStream(minOf(remaining+1,16384))
                val buf=ByteArray(8192)
                var left=remaining+1
                while(left>0 && shouldContinue()){
                    val n=input.read(buf,0,minOf(buf.size,left))
                    if(n<=0)break
                    out.write(buf,0,n);left-=n
                }
                out.toByteArray()
            }
            if(bytes.size>remaining){limited=true;return null}
            return String(bytes,Charsets.UTF_8)
        }
        val entries=zip.entries()
        while(entries.hasMoreElements()&&shouldContinue()){
            val entry=entries.nextElement()
            if(entry.isDirectory||!entry.name.lowercase(Locale.ROOT).endsWith(".css"))continue
            if(cssCount>=MAX_STYLESHEETS||cssRemaining<=0||result.size>=MAX_FAMILIES){limited=true;break}
            cssCount++
            val text=runCatching{bounded(entry,cssRemaining)}.getOrNull()?:continue
            cssRemaining=(cssRemaining-text.toByteArray(Charsets.UTF_8).size).coerceAtLeast(0)
            add(text)
        }
        for(path in currentHrefs.distinct().take(MAX_INLINE_FILES)){
            if(!shouldContinue()||inlineRemaining<=0||result.size>=MAX_FAMILIES){limited=true;break}
            val entry=zip.getEntry(path.trimStart('/'))?:continue
            val text=runCatching{bounded(entry,inlineRemaining)}.getOrNull()?:continue
            inlineRemaining=(inlineRemaining-text.toByteArray(Charsets.UTF_8).size).coerceAtLeast(0)
            val doc=Jsoup.parse(text)
            doc.select("style").forEach{add(it.data())}
            doc.select("[style]").take(4096).forEach{add(it.attr("style"))}
        }
        if(currentHrefs.size>MAX_INLINE_FILES)limited=true
        return EpubPublisherFontInventory(result.values.toList(),limited || result.size>=MAX_FAMILIES || !shouldContinue())
    }
}
