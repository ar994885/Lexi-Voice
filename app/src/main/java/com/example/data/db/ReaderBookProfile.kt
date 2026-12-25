package com.example.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Reader-local organization and time, separate from bibliographic EPUB metadata and
 * library progress. No foreign-key cascade: legacy library code sometimes REPLACEs
 * a book row with the same ID (e.g. deleting its shelf). That must not erase this data.
 */
@Entity(tableName="reader_book_profiles")
data class ReaderBookProfile(
    @PrimaryKey val bookId:Long,
    val favorite:Boolean=false,
    val rating:Int=0,
    val category:String="",
    val series:String="",
    val tags:String="",
    val readingMillis:Long=0L
)

@Dao
interface ReaderBookProfileDao {
    @Query("SELECT * FROM reader_book_profiles WHERE bookId=:bookId")
    fun observe(bookId:Long):Flow<ReaderBookProfile?>
    @Query("SELECT * FROM reader_book_profiles")
    suspend fun all():List<ReaderBookProfile>
    @Query("SELECT bookId FROM reader_book_profiles WHERE favorite=1 ORDER BY bookId")
    fun favoriteIds():Flow<List<Long>>

    // Only create a profile for an existing library row. Never recreate a deleted book.
    @Query("""INSERT OR IGNORE INTO reader_book_profiles (bookId,favorite,rating,category,series,tags,readingMillis)
        SELECT id,0,0,'','','',0 FROM books WHERE id=:bookId""")
    suspend fun ensure(bookId:Long)
    @Query("UPDATE reader_book_profiles SET favorite=:favorite WHERE bookId=:bookId")
    suspend fun updateFavorite(bookId:Long,favorite:Boolean)
    @Query("UPDATE reader_book_profiles SET rating=:rating WHERE bookId=:bookId")
    suspend fun updateRating(bookId:Long,rating:Int)
    @Query("UPDATE reader_book_profiles SET category=:category,series=:series,tags=:tags WHERE bookId=:bookId")
    suspend fun updateOrganization(bookId:Long,category:String,series:String,tags:String)
    @Query("UPDATE reader_book_profiles SET readingMillis=MIN(3153600000000,readingMillis+:millis) WHERE bookId=:bookId")
    suspend fun incrementReading(bookId:Long,millis:Long)
    @Query("UPDATE reader_book_profiles SET readingMillis=MAX(readingMillis,:millis) WHERE bookId=:bookId")
    suspend fun mergeReading(bookId:Long,millis:Long)

    @Transaction
    suspend fun setFavorite(bookId:Long,favorite:Boolean){ensure(bookId);updateFavorite(bookId,favorite)}
    @Transaction
    suspend fun setRating(bookId:Long,rating:Int){ensure(bookId);updateRating(bookId,rating.coerceIn(0,5))}
    @Transaction
    suspend fun setOrganization(bookId:Long,category:String,series:String,tags:String){
        ensure(bookId)
        updateOrganization(bookId,category.trim().take(100),series.trim().take(160),
            tags.split(',').map{it.trim().take(48)}.filter{it.isNotBlank()}.distinctBy{it.lowercase(java.util.Locale.ROOT)}.take(24).joinToString(", "))
    }
    @Transaction
    suspend fun recordReading(bookId:Long,millis:Long){
        if(millis<=0L)return
        ensure(bookId);incrementReading(bookId,millis.coerceAtMost(60_000L))
    }

    /** Only new profile fields; never deletes books or changes their playback positions. */
    @Query("DELETE FROM reader_book_profiles WHERE bookId IN (:ids)")
    suspend fun deleteProfiles(ids:List<Long>)

    @Transaction
    suspend fun restoreProfile(profile:ReaderBookProfile, applyOrganization:Boolean) {
        ensure(profile.bookId)
        if(applyOrganization){
            updateFavorite(profile.bookId,profile.favorite)
            updateRating(profile.bookId,profile.rating.coerceIn(0,5))
            setOrganization(profile.bookId,profile.category,profile.series,profile.tags)
        }
        mergeReading(profile.bookId,profile.readingMillis.coerceIn(0L,3153600000000L))
    }
}
