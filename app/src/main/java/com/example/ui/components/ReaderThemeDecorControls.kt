package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.example.data.prefs.ReaderPaperTexture
import com.example.data.prefs.ReaderSavedPalette
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.ReaderThemeDecor
import com.example.data.prefs.readerColorHex
import com.example.data.prefs.readerContrastRatio
import com.example.ui.theme.ReaderThemeMode
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReaderThemeDecorControls(settings: ReaderSettings, update: ((ReaderSettings)->ReaderSettings)->Unit,
    onPickBackground: () -> Unit, onUseCoverBackground: (() -> Unit)?, backgroundImportRunning: Boolean) {
    val decor=settings.themeDecor
    fun modify(transform:(ReaderThemeDecor)->ReaderThemeDecor)=update { it.copy(themeDecor=transform(it.themeDecor)) }
    val theme=settings.themeMode
    fun hex(c:Color)=String.format(Locale.US,"#%06X",c.toArgb() and 0xffffff)
    val custom=theme==ReaderThemeMode.CUSTOM
    val bg=if(custom) readerColorHex(settings.customThemeBgHex) ?: hex(theme.background) else hex(theme.background)
    val text=if(custom) readerColorHex(settings.customThemeTextHex) ?: hex(theme.text) else hex(theme.text)
    val link=if(custom) readerColorHex(settings.customThemeLinkHex) ?: "#1D60A6" else if(theme.isDark) "#8CC4FF" else "#1D60A6"
    val contrast=readerContrastRatio(bg,text) ?: 0.0
    if(contrast<4.5) Text("Low text contrast (${String.format(Locale.US,"%.1f",contrast)}:1). Consider a stronger contrast for long reading.",
        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
    HorizontalDivider()
    Text("Saved themes",style=MaterialTheme.typography.titleMedium)
    var name by remember { mutableStateOf("") }
    val unique=name.trim().isNotBlank() && decor.savedPalettes.none { it.name.equals(name.trim(),true) }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(name,{name=it.take(48)},label={Text("Save palette as")},singleLine=true,modifier=Modifier.weight(1f))
        TextButton(enabled=unique && decor.savedPalettes.size<24,onClick={
            val saved=ReaderSavedPalette(name.trim(),bg,text,link,decor.footerHex)
            modify { old -> if(old.savedPalettes.size<24 && old.savedPalettes.none{it.name.equals(saved.name,true)})
                old.copy(savedPalettes=old.savedPalettes+saved) else old }
            name=""
        }) { Text("Save") }
    }
    decor.savedPalettes.forEach { p ->
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Surface(shape=RoundedCornerShape(8.dp),color=Color(android.graphics.Color.parseColor(p.background)),
                contentColor=Color(android.graphics.Color.parseColor(p.text)), modifier=Modifier.weight(1f),
                onClick={ update { it.copy(themeMode=ReaderThemeMode.CUSTOM,customThemeBgHex=p.background,
                    customThemeTextHex=p.text,customThemeLinkHex=p.link,
                    themeDecor=it.themeDecor.copy(footerHex=p.footer)) } }) {
                Text(p.name,modifier=Modifier.padding(horizontal=12.dp,vertical=9.dp))
            }
            TextButton(onClick={modify{it.copy(savedPalettes=it.savedPalettes.filterNot{saved->saved.name==p.name})}}) { Text("Remove") }
        }
    }
    ReaderSwitchRow("Override book colors","Use selected colors for prose, headings and links while retaining publisher layout",
        decor.overridePublisherColors,"reader_theme_override") { v->modify{it.copy(overridePublisherColors=v)} }
    var footer by remember(decor.footerHex){mutableStateOf(decor.footerHex)}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(footer,{footer=it.take(7)},label={Text("Footer color (#RRGGBB)")},singleLine=true,modifier=Modifier.weight(1f))
        TextButton(enabled=footer.isBlank()||readerColorHex(footer)!=null,onClick={modify{it.copy(footerHex=readerColorHex(footer).orEmpty())}}){Text("Apply")}
    }
    TextButton(onClick={modify{it.copy(footerHex="")}}){Text("Use theme footer color")}
    HorizontalDivider()
    Text("Eye care & screen tone",style=MaterialTheme.typography.titleMedium)
    Text("Warm filter: ${decor.warmth}%")
    ReaderSettledSlider(decor.warmth.toFloat(),{ v->modify{it.copy(warmth=v.roundToInt())} },0f..60f)
    Text("Extra dimmer: ${decor.dimmer}%")
    ReaderSettledSlider(decor.dimmer.toFloat(),{ v->modify{it.copy(dimmer=v.roundToInt())} },0f..70f)
    Text("Paper texture",style=MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        ReaderPaperTexture.entries.forEach{t->
            if(t != ReaderPaperTexture.CUSTOM || decor.customBackgroundId.isNotBlank())
                FilterChip(selected=decor.texture==t,onClick={modify{it.copy(texture=t)}},label={Text(t.label)})
        }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        OutlinedButton(onClick=onPickBackground,enabled=!backgroundImportRunning,modifier=Modifier.weight(1f)){Text(if(backgroundImportRunning) "Preparing…" else "Choose image")}
        if(onUseCoverBackground!=null) OutlinedButton(onClick=onUseCoverBackground,enabled=!backgroundImportRunning,modifier=Modifier.weight(1f)){Text("Use book cover")}
    }
    if(decor.texture==ReaderPaperTexture.CUSTOM && decor.customBackgroundId.isNotBlank()){
        Text("Background softness")
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            listOf("None","Soft","Medium","Strong").forEachIndexed{i,label->
                FilterChip(selected=decor.backgroundBlur==i,onClick={modify{it.copy(backgroundBlur=i)}},label={Text(label)})
            }
        }
    }
    if(decor.texture!=ReaderPaperTexture.NONE){
        Text("Texture intensity: ${decor.textureOpacity}%")
        ReaderSettledSlider(decor.textureOpacity.toFloat(),{v->modify{it.copy(textureOpacity=v.roundToInt())}},0f..100f)
    }
    ReaderSwitchRow("Apply texture to Library","Mirror the background softly behind books; app theme and text contrast stay unchanged",
        decor.applyBackgroundToLibrary,"reader_background_library"){v->modify{it.copy(applyBackgroundToLibrary=v)}}
    ReaderSwitchRow("Invert images in dark themes","Invert illustrated page images only when using a dark reading palette",
        decor.invertImagesInDark,"reader_theme_invert") {v->modify{it.copy(invertImagesInDark=v)}}
    ReaderSwitchRow("Transparent image backgrounds","Remove CSS background fills from images and figures; does not erase pixels",
        decor.transparentImages,"reader_theme_transparent") {v->modify{it.copy(transparentImages=v)}}
    OutlinedButton(onClick={modify{ReaderThemeDecor(savedPalettes=it.savedPalettes)}},modifier=Modifier.fillMaxWidth()){
        Text("Reset theme extras")
    }
}
