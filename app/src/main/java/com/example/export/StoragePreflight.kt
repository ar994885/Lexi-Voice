package com.example.export

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.VisibleForTesting
import java.io.File
import java.io.IOException
import java.util.Locale

sealed interface SpaceProbe {
    data class Known(val availableBytes: Long) : SpaceProbe
    data object Unknown : SpaceProbe
}

sealed interface SpaceCheck {
    data object Allowed : SpaceCheck
    data object Unknown : SpaceCheck
    data class Insufficient(val need: Long, val available: Long) : SpaceCheck
}

sealed interface PreflightVerdict {
    data class Proceeding(val destinationUnknown: Boolean = false) : PreflightVerdict
    data class Insufficient(
        val message: String,
        val needBytes: Long,
        val availableBytes: Long
    ) : PreflightVerdict
}

class LowStorageException(message: String, cause: Throwable? = null) : IOException(message, cause)

object StoragePreflight {

    const val ORDINARY_CUSHION_BYTES: Long = 20L * 1024L * 1024L
    const val RESCUE_BACKUP_CUSHION_BYTES: Long = 2L * 1024L * 1024L
    const val EPUBCHECK_DOWNLOAD_BYTES: Long = 22L * 1024L * 1024L
    const val BACKGROUND_DERIVATIVES_ESTIMATE_BYTES: Long = 4L * 1024L * 1024L

    private const val DECIMAL_MB = 1_000_000L
    private const val DECIMAL_GB = 1_000_000_000L

    interface ProbeBackend {
        fun probeDirectory(dir: File?): SpaceProbe
        fun probeUriVolume(context: Context, uri: Uri?): SpaceProbe
        fun sameVolume(context: Context, dirA: File?, dirB: File?): Boolean
        fun queryDeclaredSize(context: Context, uri: Uri?): Long?
    }

    @VisibleForTesting
    @Volatile
    internal var backendOverride: ProbeBackend? = null

    private val backend: ProbeBackend
        get() = backendOverride ?: SystemProbeBackend

    private object SystemProbeBackend : ProbeBackend {
        override fun probeDirectory(dir: File?): SpaceProbe {
            val existing = nearestExistingDirectory(dir) ?: return SpaceProbe.Unknown
            return runCatching {
                val stat = StatFs(existing.absolutePath)
                if (stat.blockCountLong <= 0L || stat.blockSizeLong <= 0L) {
                    val usable = existing.usableSpace
                    if (usable >= 0L && existing.totalSpace > 0L) SpaceProbe.Known(usable)
                    else SpaceProbe.Unknown
                } else {
                    val avail = stat.availableBytes
                    if (avail >= 0L) SpaceProbe.Known(avail) else SpaceProbe.Unknown
                }
            }.getOrElse { SpaceProbe.Unknown }
        }

        override fun probeUriVolume(context: Context, uri: Uri?): SpaceProbe {
            if (uri == null) return SpaceProbe.Unknown
            if (uri.scheme.equals("file", ignoreCase = true)) {
                val path = uri.path ?: return SpaceProbe.Unknown
                val f = File(path)
                return probeDirectory(f.parentFile ?: f)
            }
            // SAF content:// providers frequently hide or approximate backing volumes and may
            // point to cloud/removable storage; never fabricate 0 or assume internal Downloads.
            return SpaceProbe.Unknown
        }

        override fun sameVolume(context: Context, dirA: File?, dirB: File?): Boolean {
            val existingA = nearestExistingDirectory(dirA) ?: return false
            val existingB = nearestExistingDirectory(dirB) ?: return false
            val canonA = runCatching { existingA.canonicalFile }.getOrDefault(existingA)
            val canonB = runCatching { existingB.canonicalFile }.getOrDefault(existingB)
            if (canonA == canonB) return true

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val uuidsMatch = runCatching {
                    val sm = context.getSystemService(StorageManager::class.java) ?: return@runCatching null
                    val uA = sm.getUuidForPath(canonA)
                    val uB = sm.getUuidForPath(canonB)
                    uA == uB
                }.getOrNull()
                if (uuidsMatch != null) return uuidsMatch
            }

            return runCatching {
                Os.stat(canonA.absolutePath).st_dev == Os.stat(canonB.absolutePath).st_dev
            }.getOrDefault(false)
        }

        override fun queryDeclaredSize(context: Context, uri: Uri?): Long? {
            if (uri == null) return null
            if (uri.scheme.equals("file", ignoreCase = true)) {
                val path = uri.path ?: return null
                return File(path).takeIf { it.isFile }?.length()?.takeIf { it > 0L }
            }
            val queried = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                        cursor.getLong(idx).takeIf { it > 0L }
                    } else null
                }
            }.getOrNull()
            if (queried != null && queried > 0L) return queried

            return runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length.takeIf { it > 0L }
                }
            }.getOrNull()
        }
    }

    internal fun nearestExistingDirectory(path: File?): File? {
        var cur = path
        while (cur != null && !cur.exists()) {
            cur = cur.parentFile
        }
        return if (cur != null && cur.isFile) cur.parentFile else cur
    }

    fun addSafe(a: Long, b: Long): Long {
        val sa = a.coerceAtLeast(0L)
        val sb = b.coerceAtLeast(0L)
        return if (Long.MAX_VALUE - sa < sb) Long.MAX_VALUE else sa + sb
    }

    fun mulSafe(a: Long, b: Long): Long {
        val sa = a.coerceAtLeast(0L)
        val sb = b.coerceAtLeast(0L)
        if (sa == 0L || sb == 0L) return 0L
        return if (sa > Long.MAX_VALUE / sb) Long.MAX_VALUE else sa * sb
    }

    fun checkSpace(probe: SpaceProbe, bytes: Long, cushion: Long = ORDINARY_CUSHION_BYTES): SpaceCheck {
        val needed = addSafe(bytes, cushion)
        return when (probe) {
            is SpaceProbe.Known -> if (probe.availableBytes >= needed) {
                SpaceCheck.Allowed
            } else {
                SpaceCheck.Insufficient(need = needed, available = probe.availableBytes.coerceAtLeast(0L))
            }
            SpaceProbe.Unknown -> SpaceCheck.Unknown
        }
    }

    fun probeDirectory(dir: File?): SpaceProbe = backend.probeDirectory(dir)

    fun probeUriVolume(context: Context, uri: Uri?): SpaceProbe = backend.probeUriVolume(context, uri)

    fun sameVolume(context: Context, dirA: File?, dirB: File?): Boolean = backend.sameVolume(context, dirA, dirB)

    fun queryDeclaredSize(context: Context, uri: Uri?): Long? = backend.queryDeclaredSize(context, uri)

    fun isOutOfSpaceError(t: Throwable?): Boolean {
        var cur = t
        val visited = HashSet<Throwable>()
        var depth = 0
        while (cur != null && depth < 12 && visited.add(cur)) {
            if (cur is LowStorageException) return true
            if (cur is ErrnoException && cur.errno == OsConstants.ENOSPC) return true
            val msg = cur.message.orEmpty().lowercase(Locale.ROOT)
            if (msg.contains("no space left") ||
                msg.contains("enospc") ||
                msg.contains("not enough space") ||
                msg.contains("disk full") ||
                msg.contains("insufficient storage")
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    fun formatNeedMb(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        if (safe == 0L) return "0 MB"
        if (safe >= DECIMAL_GB) {
            return String.format(Locale.US, "%.2f GB", safe.toDouble() / DECIMAL_GB.toDouble())
        }
        val mb = ((safe + DECIMAL_MB - 1L) / DECIMAL_MB).coerceAtLeast(1L)
        return "$mb MB"
    }

    fun formatAvailableMb(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        if (safe == 0L) return "0 MB"
        if (safe < DECIMAL_MB) return "< 1 MB"
        if (safe >= DECIMAL_GB) {
            return String.format(Locale.US, "%.2f GB", safe.toDouble() / DECIMAL_GB.toDouble())
        }
        return "${safe / DECIMAL_MB} MB"
    }

    internal data class AudioExportBytesEstimate(
        val expectedOutputBytes: Long,
        val peakCacheTempBytes: Long
    )

    internal fun estimateAudioExportBytes(
        chapters: List<ExportChapterRequest>,
        speechRate: Float,
        includeCover: Boolean,
        includeSyncMap: Boolean
    ): AudioExportBytesEstimate {
        if (chapters.isEmpty()) return AudioExportBytesEstimate(0L, 0L)
        val rate = speechRate.takeIf { it.isFinite() && it in 0.25f..4.0f } ?: 1.0f
        val totalMinutes = chapters.sumOf { it.estimatedMinutes.coerceAtLeast(1).toLong() }
        val totalSec = ((totalMinutes * 60.0) / rate).toLong().coerceAtLeast(chapters.size * 15L)
        val mp3Bytes = mulSafe(totalSec, 96_000L / 8L)
        val extras = (if (includeCover) 512L * 1024L else 0L) + (if (includeSyncMap) 256L * 1024L else 0L)
        val outputBytes = addSafe(mp3Bytes, extras)

        // Single-chapter temp WAV PCM (~24 kHz mono 16-bit = 48 KB/s) + single-chapter temp MP3.
        val peakChapterMinutes = chapters.maxOf { it.estimatedMinutes.coerceAtLeast(1) }.toLong()
        val peakSec = ((peakChapterMinutes * 60.0) / rate).toLong().coerceAtLeast(15L)
        val peakWavBytes = mulSafe(peakSec, 48_000L)
        val peakMp3Temp = mulSafe(peakSec, 12_000L)
        val peakCache = addSafe(addSafe(peakWavBytes, peakMp3Temp), 1024L * 1024L)
        return AudioExportBytesEstimate(
            expectedOutputBytes = outputBytes,
            peakCacheTempBytes = peakCache
        )
    }

    internal fun preflightVolumes(
        context: Context,
        cacheDir: File?,
        cacheBytes: Long,
        outputDir: File?,
        outputUri: Uri?,
        outputBytes: Long,
        cushion: Long = ORDINARY_CUSHION_BYTES,
        buildInsufficientMessage: (location: String, needBytes: Long, availableBytes: Long) -> String
    ): PreflightVerdict {
        val localOutDir = outputDir ?: outputUri?.takeIf { it.scheme.equals("file", ignoreCase = true) }?.path?.let {
            val f = File(it)
            f.parentFile ?: f
        }

        if (cacheDir != null && localOutDir != null && cacheBytes > 0L && outputBytes > 0L && sameVolume(context, cacheDir, localOutDir)) {
            val combinedNeed = addSafe(cacheBytes, outputBytes)
            val probe = probeDirectory(cacheDir)
            return when (val check = checkSpace(probe, combinedNeed, cushion)) {
                is SpaceCheck.Insufficient -> PreflightVerdict.Insufficient(
                    message = buildInsufficientMessage("in storage", check.need, check.available),
                    needBytes = check.need,
                    availableBytes = check.available
                )
                SpaceCheck.Allowed -> PreflightVerdict.Proceeding(destinationUnknown = false)
                SpaceCheck.Unknown -> PreflightVerdict.Proceeding(destinationUnknown = true)
            }
        }

        if (cacheDir != null && cacheBytes > 0L) {
            when (val cacheCheck = checkSpace(probeDirectory(cacheDir), cacheBytes, cushion)) {
                is SpaceCheck.Insufficient -> return PreflightVerdict.Insufficient(
                    message = buildInsufficientMessage("in app storage", cacheCheck.need, cacheCheck.available),
                    needBytes = cacheCheck.need,
                    availableBytes = cacheCheck.available
                )
                SpaceCheck.Allowed, SpaceCheck.Unknown -> Unit
            }
        }

        val outProbe = when {
            localOutDir != null -> probeDirectory(localOutDir)
            outputUri != null -> probeUriVolume(context, outputUri)
            else -> SpaceProbe.Unknown
        }
        if (outputBytes > 0L) {
            when (val outCheck = checkSpace(outProbe, outputBytes, cushion)) {
                is SpaceCheck.Insufficient -> return PreflightVerdict.Insufficient(
                    message = buildInsufficientMessage("at the destination", outCheck.need, outCheck.available),
                    needBytes = outCheck.need,
                    availableBytes = outCheck.available
                )
                SpaceCheck.Allowed -> return PreflightVerdict.Proceeding(destinationUnknown = false)
                SpaceCheck.Unknown -> return PreflightVerdict.Proceeding(destinationUnknown = true)
            }
        }
        return PreflightVerdict.Proceeding(destinationUnknown = outProbe is SpaceProbe.Unknown)
    }

    fun preflightAudioExport(
        context: Context,
        chapters: List<ExportChapterRequest>,
        speechRate: Float,
        includeCover: Boolean,
        includeSyncMap: Boolean,
        outputTreeUri: String
    ): PreflightVerdict {
        val est = estimateAudioExportBytes(chapters, speechRate, includeCover, includeSyncMap)
        val uri = runCatching { Uri.parse(outputTreeUri) }.getOrNull()
        return preflightVolumes(
            context = context,
            cacheDir = context.cacheDir,
            cacheBytes = est.peakCacheTempBytes,
            outputDir = null,
            outputUri = uri,
            outputBytes = est.expectedOutputBytes,
            cushion = ORDINARY_CUSHION_BYTES
        ) { where, need, avail ->
            "Not enough storage to export these MP3 chapters. Need about ${formatNeedMb(need)} of free space $where; ${formatAvailableMb(avail)} available. Choose fewer chapters or free space."
        }
    }

    fun preflightAudioChapter(
        context: Context,
        currentAndRemainingChapters: List<ExportChapterRequest>,
        speechRate: Float,
        includeCover: Boolean,
        includeSyncMap: Boolean,
        outputTreeUri: String
    ): PreflightVerdict {
        val first = currentAndRemainingChapters.firstOrNull()
            ?: return PreflightVerdict.Proceeding(destinationUnknown = false)
        val singleEst = estimateAudioExportBytes(listOf(first), speechRate, includeCover, includeSyncMap)
        val remEst = estimateAudioExportBytes(currentAndRemainingChapters, speechRate, includeCover, includeSyncMap)
        val uri = runCatching { Uri.parse(outputTreeUri) }.getOrNull()
        return preflightVolumes(
            context = context,
            cacheDir = context.cacheDir,
            cacheBytes = singleEst.peakCacheTempBytes,
            outputDir = null,
            outputUri = uri,
            outputBytes = remEst.expectedOutputBytes,
            cushion = ORDINARY_CUSHION_BYTES
        ) { where, need, avail ->
            "Not enough storage to continue exporting MP3 chapters. Need about ${formatNeedMb(need)} of free space $where; ${formatAvailableMb(avail)} available. Previously saved chapters were kept."
        }
    }

    fun preflightEditedEpub(
        context: Context,
        sourceFileKey: String,
        isDirectPath: Boolean,
        coverOverrideBytes: Long,
        destinationUri: Uri
    ): PreflightVerdict {
        val sourceSize = runCatching {
            if (isDirectPath) File(sourceFileKey).takeIf { it.isFile }?.length()?.takeIf { it > 0L }
            else queryDeclaredSize(context, Uri.parse(sourceFileKey))
        }.getOrNull()

        val cacheStaging = if (!isDirectPath) sourceSize ?: 0L else 0L
        val estimatedOutput = addSafe(sourceSize ?: coverOverrideBytes, coverOverrideBytes)
        return preflightVolumes(
            context = context,
            cacheDir = context.cacheDir,
            cacheBytes = cacheStaging,
            outputDir = null,
            outputUri = destinationUri,
            outputBytes = estimatedOutput,
            cushion = ORDINARY_CUSHION_BYTES
        ) { where, need, avail ->
            "Not enough storage to export this edited EPUB. Need about ${formatNeedMb(need)} of free space $where; ${formatAvailableMb(avail)} available. Your original book was not changed."
        }
    }

    fun preflightEpubCheckDownload(context: Context): PreflightVerdict {
        val probe = probeDirectory(context.filesDir)
        return when (val check = checkSpace(probe, EPUBCHECK_DOWNLOAD_BYTES, ORDINARY_CUSHION_BYTES)) {
            is SpaceCheck.Insufficient -> PreflightVerdict.Insufficient(
                message = "Not enough storage to download EPUBCheck. Need about ${formatNeedMb(check.need)} of free space in app storage; ${formatAvailableMb(check.available)} available.",
                needBytes = check.need,
                availableBytes = check.available
            )
            SpaceCheck.Allowed, SpaceCheck.Unknown -> PreflightVerdict.Proceeding(destinationUnknown = false)
        }
    }

    fun preflightEpubCheckValidate(context: Context, uri: Uri): PreflightVerdict {
        val sourceSize = queryDeclaredSize(context, uri) ?: 0L
        if (sourceSize <= 0L) return PreflightVerdict.Proceeding(destinationUnknown = false)
        val probe = probeDirectory(context.cacheDir)
        return when (val check = checkSpace(probe, sourceSize, ORDINARY_CUSHION_BYTES)) {
            is SpaceCheck.Insufficient -> PreflightVerdict.Insufficient(
                message = "Not enough cache space to run official EPUBCheck (${formatNeedMb(check.need)} needed, ${formatAvailableMb(check.available)} available). Your exported EPUB was not deleted.",
                needBytes = check.need,
                availableBytes = check.available
            )
            SpaceCheck.Allowed, SpaceCheck.Unknown -> PreflightVerdict.Proceeding(destinationUnknown = false)
        }
    }

    fun preflightTempEpubStaging(context: Context, uri: Uri): PreflightVerdict {
        val declared = queryDeclaredSize(context, uri) ?: 0L
        if (declared <= 0L) return PreflightVerdict.Proceeding(destinationUnknown = false)
        val probe = probeDirectory(context.cacheDir)
        return when (val check = checkSpace(probe, declared, RESCUE_BACKUP_CUSHION_BYTES)) {
            is SpaceCheck.Insufficient -> PreflightVerdict.Insufficient(
                message = "Not enough temporary storage to read this EPUB. Need about ${formatNeedMb(check.need)} free in app cache; ${formatAvailableMb(check.available)} available.",
                needBytes = check.need,
                availableBytes = check.available
            )
            SpaceCheck.Allowed, SpaceCheck.Unknown -> PreflightVerdict.Proceeding(destinationUnknown = false)
        }
    }

    fun preflightFontImport(context: Context, uri: Uri, fontDir: File): PreflightVerdict {
        val declared = (queryDeclaredSize(context, uri) ?: 0L).coerceAtMost(32L * 1024L * 1024L)
        val probe = probeDirectory(fontDir)
        return when (val check = checkSpace(probe, declared, ORDINARY_CUSHION_BYTES)) {
            is SpaceCheck.Insufficient -> PreflightVerdict.Insufficient(
                message = "Not enough storage to import this font. Need about ${formatNeedMb(check.need)} free in app storage; ${formatAvailableMb(check.available)} available.",
                needBytes = check.need,
                availableBytes = check.available
            )
            SpaceCheck.Allowed, SpaceCheck.Unknown -> PreflightVerdict.Proceeding(destinationUnknown = false)
        }
    }

    fun preflightBackgroundImport(dir: File): PreflightVerdict {
        val probe = probeDirectory(dir)
        return when (val check = checkSpace(probe, BACKGROUND_DERIVATIVES_ESTIMATE_BYTES, ORDINARY_CUSHION_BYTES)) {
            is SpaceCheck.Insufficient -> PreflightVerdict.Insufficient(
                message = "Not enough storage to prepare this background image. Need about ${formatNeedMb(check.need)} free in app storage; ${formatAvailableMb(check.available)} available.",
                needBytes = check.need,
                availableBytes = check.available
            )
            SpaceCheck.Allowed, SpaceCheck.Unknown -> PreflightVerdict.Proceeding(destinationUnknown = false)
        }
    }

    fun preflightImageGalleryExport(destinationUri: Uri, context: Context, totalKnownBytes: Long): PreflightVerdict {
        val probe = probeUriVolume(context, destinationUri)
        return when (val check = checkSpace(probe, totalKnownBytes, ORDINARY_CUSHION_BYTES)) {
            is SpaceCheck.Insufficient -> PreflightVerdict.Insufficient(
                message = "Not enough storage at the destination to export these images. Need about ${formatNeedMb(check.need)}; ${formatAvailableMb(check.available)} available.",
                needBytes = check.need,
                availableBytes = check.available
            )
            SpaceCheck.Allowed -> PreflightVerdict.Proceeding(destinationUnknown = false)
            SpaceCheck.Unknown -> PreflightVerdict.Proceeding(destinationUnknown = true)
        }
    }

    fun preflightBackupUri(context: Context, uri: Uri, encodedBytesSize: Long): PreflightVerdict {
        val probe = probeUriVolume(context, uri)
        return when (val check = checkSpace(probe, encodedBytesSize, RESCUE_BACKUP_CUSHION_BYTES)) {
            is SpaceCheck.Insufficient -> PreflightVerdict.Insufficient(
                message = "Not enough storage to save the backup. Need about ${formatNeedMb(check.need)}; ${formatAvailableMb(check.available)} available.",
                needBytes = check.need,
                availableBytes = check.available
            )
            SpaceCheck.Allowed -> PreflightVerdict.Proceeding(destinationUnknown = false)
            SpaceCheck.Unknown -> PreflightVerdict.Proceeding(destinationUnknown = true)
        }
    }

    fun preflightBackupFile(dir: File, encodedBytesSize: Long): PreflightVerdict {
        val probe = probeDirectory(dir)
        return when (val check = checkSpace(probe, encodedBytesSize, RESCUE_BACKUP_CUSHION_BYTES)) {
            is SpaceCheck.Insufficient -> PreflightVerdict.Insufficient(
                message = "Not enough storage to save the backup mirror. Need about ${formatNeedMb(check.need)}; ${formatAvailableMb(check.available)} available.",
                needBytes = check.need,
                availableBytes = check.available
            )
            SpaceCheck.Allowed -> PreflightVerdict.Proceeding(destinationUnknown = false)
            SpaceCheck.Unknown -> PreflightVerdict.Proceeding(destinationUnknown = true)
        }
    }
}
