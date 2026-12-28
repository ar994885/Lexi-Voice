package com.example.audiobook

import com.example.epub.EpubParser
import com.example.epub.ReaderParagraph
import com.example.epub.ReaderSentence

/**
 * Pure builder and capability classifier for C2 (Read-Along from sync map text without any EPUB).
 *
 * Capabilities are kept strictly separate:
 * - [hasReadableLocalEpub]: a verified local EPUB row exists (not a foreign key hint) and is readable.
 * - [hasTranscript]: at least one sync segment carries non-blank spoken text.
 * - [hasSyncTimings]: at least one sync segment carries timing entries.
 */
data class MapTranscriptCapabilities(
    val hasReadableLocalEpub: Boolean,
    val hasTranscript: Boolean,
    val hasSyncTimings: Boolean
) {
    val canShowReadAlong: Boolean get() = hasReadableLocalEpub || hasTranscript
    val hasSyncedEpub: Boolean get() = hasReadableLocalEpub && hasSyncTimings
}

data class MapTranscriptResult(
    val payload: EpubParser.WebChapterPayload,
    /** Maps synthetic paragraph index -> exact global start timestamp in ms for direct seek. */
    val paragraphStartMs: Map<Int, Long>,
    /** Maps synthetic paragraph index -> list of sync segments contained in that paragraph. */
    val segmentsByParagraph: Map<Int, List<SyncAlignmentSegment>>
)

object MapTranscriptBuilder {

    /** Maximum sentences grouped into one synthetic block when older maps omit `paragraphIndex`. */
    private const val FALLBACK_BLOCK_MAX_SENTENCES = 4
    private const val FALLBACK_BLOCK_MAX_CHARS = 420

    fun classifyCapabilities(
        hasReadableLocalEpub: Boolean,
        segments: List<SyncAlignmentSegment>
    ): MapTranscriptCapabilities {
        val hasTimings = segments.isNotEmpty()
        val hasText = segments.any { it.text.isNotBlank() }
        return MapTranscriptCapabilities(
            hasReadableLocalEpub = hasReadableLocalEpub,
            hasTranscript = hasText,
            hasSyncTimings = hasTimings
        )
    }

    /**
     * Groups a chapter's sync segments into a display-ready [MapTranscriptResult].
     *
     * Rules:
     * - If segments carry valid `paragraphIndex >= 0`, consecutive segments sharing the same
     *   `paragraphIndex` are grouped into one paragraph.
     * - If segments predate `paragraphIndex` (`< 0`), sentences are grouped into readable blocks
     *   of up to 4 sentences / ~420 characters without pretending to know original publisher layout.
     * - Never fabricates text for blank/timing-only segments.
     */
    fun buildChapterTranscript(
        chapterIndex: Int,
        chapterTitle: String,
        segments: List<SyncAlignmentSegment>
    ): MapTranscriptResult? {
        val chapterSegs = segments
            .filter { it.chapterIndex == chapterIndex && it.text.isNotBlank() }
            .sortedWith(compareBy<SyncAlignmentSegment> { it.startMs }.thenBy { it.sentenceIndex })
        if (chapterSegs.isEmpty()) return null

        val grouped = groupSegments(chapterSegs)
        if (grouped.isEmpty()) return null

        val paragraphs = mutableListOf<ReaderParagraph>()
        val allSentences = mutableListOf<ReaderSentence>()
        val paraStarts = LinkedHashMap<Int, Long>()
        val segsByPara = LinkedHashMap<Int, List<SyncAlignmentSegment>>()

        grouped.forEachIndexed { paraIdx, blockSegs ->
            val sb = StringBuilder()
            val paraSentences = mutableListOf<ReaderSentence>()
            blockSegs.forEachIndexed { idxInPara, seg ->
                val clean = seg.text.trim()
                if (clean.isEmpty()) return@forEachIndexed
                if (sb.isNotEmpty()) sb.append(' ')
                val startInPara = sb.length
                sb.append(clean)
                val endInPara = sb.length
                val sentence = ReaderSentence(
                    globalIndex = seg.sentenceIndex,
                    paragraphIndex = paraIdx,
                    text = clean,
                    startInParagraph = startInPara,
                    endInParagraph = endInPara
                )
                paraSentences.add(sentence)
                allSentences.add(sentence)
            }
            if (paraSentences.isEmpty()) return@forEachIndexed
            paragraphs.add(
                ReaderParagraph(
                    index = paraIdx,
                    text = sb.toString(),
                    isHeading = false,
                    sentences = paraSentences
                )
            )
            paraStarts[paraIdx] = blockSegs.first().startMs
            segsByPara[paraIdx] = blockSegs
        }

        if (paragraphs.isEmpty()) return null

        val payload = EpubParser.WebChapterPayload(
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle.ifBlank { "Chapter ${chapterIndex + 1}" },
            baseUrl = "",
            htmlWithSentenceSpans = "",
            sentences = allSentences,
            paragraphs = paragraphs,
            plainText = paragraphs.joinToString("\n\n") { it.text }
        )
        return MapTranscriptResult(
            payload = payload,
            paragraphStartMs = paraStarts,
            segmentsByParagraph = segsByPara
        )
    }

    /**
     * Resolves a [ReadAlongGlowSource] directly from a map-backed [MapTranscriptResult] without
     * needing any EPUB reconciliation.
     */
    fun resolveGlowSource(
        transcript: MapTranscriptResult?,
        activeSentenceIndex: Int,
        activeTimings: List<WordTiming>
    ): ReadAlongGlowSource? {
        if (transcript == null || activeSentenceIndex < 0 || activeTimings.isEmpty()) return null
        for (para in transcript.payload.paragraphs) {
            val segs = transcript.segmentsByParagraph[para.index] ?: continue
            if (segs.none { it.sentenceIndex == activeSentenceIndex }) continue
            val sent = para.sentences.firstOrNull { it.globalIndex == activeSentenceIndex } ?: continue
            if (sent.startInParagraph < 0 || sent.endInParagraph > para.text.length) return null
            if (para.text.substring(sent.startInParagraph, sent.endInParagraph) != sent.text) return null
            return ReadAlongGlowSource(
                paragraphIndex = para.index,
                sentenceStartInParagraph = sent.startInParagraph,
                sentenceText = sent.text,
                timings = activeTimings
            )
        }
        return null
    }

    fun findActiveParagraphIndex(
        transcript: MapTranscriptResult?,
        activeSentenceIndex: Int
    ): Int {
        if (transcript == null || activeSentenceIndex < 0) return -1
        return transcript.payload.paragraphs.indexOfFirst { para ->
            transcript.segmentsByParagraph[para.index]?.any { it.sentenceIndex == activeSentenceIndex } == true
        }
    }

    private fun groupSegments(chapterSegs: List<SyncAlignmentSegment>): List<List<SyncAlignmentSegment>> {
        val result = mutableListOf<List<SyncAlignmentSegment>>()
        var current = mutableListOf<SyncAlignmentSegment>()
        var currentParaId = Int.MIN_VALUE
        var currentChars = 0

        for (seg in chapterSegs) {
            val textLen = seg.text.trim().length
            val segParaId = seg.paragraphIndex
            val startNewBlock = when {
                current.isEmpty() -> false
                segParaId >= 0 && currentParaId >= 0 -> segParaId != currentParaId
                segParaId >= 0 || currentParaId >= 0 -> true
                else -> current.size >= FALLBACK_BLOCK_MAX_SENTENCES ||
                    (currentChars + 1 + textLen) > FALLBACK_BLOCK_MAX_CHARS
            }
            if (startNewBlock) {
                result.add(current)
                current = mutableListOf()
                currentChars = 0
            }
            current.add(seg)
            currentParaId = segParaId
            currentChars += if (currentChars == 0) textLen else 1 + textLen
        }
        if (current.isNotEmpty()) result.add(current)
        return result
    }
}
