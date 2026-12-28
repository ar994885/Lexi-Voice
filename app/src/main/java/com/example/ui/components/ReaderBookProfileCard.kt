package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.ReaderBookProfile
import java.util.Locale

internal fun formatReaderTime(millis:Long):String {
    val minutes=(millis.coerceAtLeast(0L)/60_000)
    if(millis<=0L)return "Not tracked"
    if(minutes<1)return "<1 min"
    val hours=minutes/60
    return if(hours==0L)"$minutes min" else "$hours h ${minutes%60} min"
}

@Composable
internal fun ReaderBookProfileCard(
    profile:ReaderBookProfile,
    onFavorite:(Boolean)->Unit,
    onRate:(Int)->Unit,
    onOrganization:(String,String,String)->Unit
) {
    var editing by remember(profile.bookId) { mutableStateOf(false) }
    LexiCard(flat = true) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            Text("Reading details",style=MaterialTheme.typography.titleMedium)
            FilterChip(selected=profile.favorite,onClick={onFavorite(!profile.favorite)},
                leadingIcon={Icon(if(profile.favorite)Icons.Default.Favorite else Icons.Default.FavoriteBorder,null,Modifier.size(18.dp))},
                label={Text("Favorite")},modifier=Modifier.testTag("book_info_favorite"))
        }
        Text("Time in reader",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(formatReaderTime(profile.readingMillis),style=MaterialTheme.typography.titleLarge)
        Text("Foreground reading time recorded since this update. Background audiobook playback is not counted.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.padding(vertical=10.dp))
        Text("Your rating",style=MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            (1..5).forEach { stars ->
                IconButton(onClick={onRate(if(profile.rating==stars)0 else stars)},
                    modifier=Modifier.weight(1f).testTag("book_rating_$stars")) {
                    Icon(if(stars<=profile.rating)Icons.Default.Star else Icons.Default.StarBorder,
                        contentDescription="Rate $stars out of 5",tint=if(stars<=profile.rating)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TextButton(onClick={onRate(0)},enabled=profile.rating>0){Text("Clear")}
        }
        HorizontalDivider(Modifier.padding(vertical=10.dp))
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            Text("Library organization",style=MaterialTheme.typography.titleSmall)
            TextButton(onClick={editing=true},modifier=Modifier.testTag("book_edit_organization")){Text("Edit")}
        }
        Text(if(profile.category.isBlank())"Category: not set" else "Category: ${profile.category}",
            style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
        Text(if(profile.series.isBlank())"Series / volume: not set" else "Series / volume: ${profile.series}",
            style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
        if(profile.tags.isNotBlank()) Text("Tags: ${profile.tags}",style=MaterialTheme.typography.bodySmall,maxLines=3,overflow=TextOverflow.Ellipsis)
        Text("Personal labels are saved locally; EPUB metadata and shelves are unchanged.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if(editing) {
        var category by remember{mutableStateOf(profile.category)}
        var series by remember{mutableStateOf(profile.series)}
        var tags by remember{mutableStateOf(profile.tags)}
        AlertDialog(onDismissRequest={editing=false},title={Text("Organize this book")},
            text={
                Column(Modifier.heightIn(max=380.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value=category,onValueChange={category=it.take(100)},label={Text("Category")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    OutlinedTextField(value=series,onValueChange={series=it.take(160)},label={Text("Series / volume")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    OutlinedTextField(value=tags,onValueChange={tags=it.take(1200)},label={Text("Tags, separated by commas")},modifier=Modifier.fillMaxWidth())
                }
            },
            confirmButton={TextButton(onClick={onOrganization(category,series,tags);editing=false}){Text("Save")}},
            dismissButton={TextButton(onClick={editing=false}){Text("Cancel")}})
    }
}
