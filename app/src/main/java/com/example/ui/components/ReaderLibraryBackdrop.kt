package com.example.ui.components

import android.graphics.BitmapFactory
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.data.prefs.ReaderLibraryTexture
import com.example.data.prefs.ReaderPaperTexture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/** A cached, subdued backdrop only. No WebView, no reader palette forced onto library controls. */
@Composable
internal fun Modifier.readerLibraryBackdrop(config:ReaderLibraryTexture):Modifier {
    if(!config.enabled)return this
    val context=LocalContext.current
    val base=MaterialTheme.colorScheme.background
    val tone=MaterialTheme.colorScheme.onBackground
    val opacity=config.intensity.coerceIn(0,100)/100f
    val image by key(config.backgroundId,config.blur,config.texture){
        produceState<ImageBitmap?>(null){
            if(config.texture!=ReaderPaperTexture.CUSTOM)return@produceState
            value=withContext(Dispatchers.IO){
                ReaderBackgroundStore.libraryFile(context,config.backgroundId,config.blur)?.let{file->
                    runCatching{BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=2})?.asImageBitmap()}.getOrNull()
                }
            }
        }
    }
    return this.drawWithCache {
        val pattern=Path()
        val step=when(config.texture){ReaderPaperTexture.STARS->38.dp.toPx();ReaderPaperTexture.LINEN->5.dp.toPx();ReaderPaperTexture.PARCHMENT->13.dp.toPx();else->9.dp.toPx()}.coerceAtLeast(4f)
        if(config.texture==ReaderPaperTexture.LINEN){
            var x=0f;while(x<size.width){pattern.moveTo(x,0f);pattern.lineTo(x+0.5f,0f);pattern.lineTo(x+0.5f,size.height);pattern.lineTo(x,size.height);pattern.close();x+=step}
            var y=0f;while(y<size.height){pattern.moveTo(0f,y);pattern.lineTo(size.width,y);pattern.lineTo(size.width,y+0.5f);pattern.lineTo(0f,y+0.5f);pattern.close();y+=step}
        }else if(config.texture==ReaderPaperTexture.STARS || config.texture==ReaderPaperTexture.PAPER || config.texture==ReaderPaperTexture.PARCHMENT){
            val radius=if(config.texture==ReaderPaperTexture.STARS)1.dp.toPx() else 0.45.dp.toPx()
            var y=step/2
            while(y<size.height){var x=step/2+if((y/step).toInt()%2==0)0f else step/3
                while(x<size.width){pattern.addOval(androidx.compose.ui.geometry.Rect(x-radius,y-radius,x+radius,y+radius));x+=step};y+=step}
        }
        val mist=if(config.texture==ReaderPaperTexture.MIST)Brush.radialGradient(
            listOf(tone.copy(alpha=opacity*.10f),tone.copy(alpha=0f)),
            center=androidx.compose.ui.geometry.Offset(size.width*.23f,size.height*.16f),
            radius=max(size.width,size.height).coerceAtLeast(1f)*.8f)else null
        val img=image
        val scale=if(img!=null)max(size.width/img.width,size.height/img.height) else 1f
        val dest=if(img!=null)IntSize((img.width*scale).roundToInt().coerceAtLeast(1),(img.height*scale).roundToInt().coerceAtLeast(1)) else IntSize.Zero
        val offset=IntOffset(((size.width-dest.width)/2).roundToInt(),((size.height-dest.height)/2).roundToInt())
        onDrawBehind{
            drawRect(base)
            if(img!=null)clipRect{drawImage(img,dstOffset=offset,dstSize=dest,alpha=opacity*.18f)}
            else if(mist!=null)drawRect(mist)
            else drawPath(pattern,tone.copy(alpha=opacity*.09f))
        }
    }
}
