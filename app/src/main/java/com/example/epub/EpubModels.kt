package com.example.epub

data class EpubIndexedMetadata(
    val title: String,
    val author: String,
    val language: String,
    val coverPath: String?,
    val chapterCount: Int
)

data class EpubChapterSummary(
    /** Position in the merged list: 0-based, contiguous, front matter included. */
    val index: Int,
    val title: String,
    /**
     * The document the chapter starts in.
     *
     * Kept as its own field because dozens of call sites read it, and because it is what a
     * table-of-contents entry points at. [hrefs] is the authoritative list.
     */
    val href: String,
    /**
     * Every spine document that makes up this chapter, in reading order, [href] first.
     *
     * Converters split long chapters across several files (`…_part1.xhtml`,
     * `…_scare_1.xhtml`, `…_part2.xhtml`); those documents are one chapter, not four.
     * Empty on summaries built by hand (export requests, tests) — read [allHrefs] instead of
     * this field, and the "one document" case needs no special handling.
     */
    val hrefs: List<String> = emptyList(),
    val wordCount: Int = 0,
    val estimatedMinutes: Int = 1,
    /**
     * A document before the story starts — cover, information, synopsis, table of contents.
     *
     * It stays in the list, because it is part of the book and the table of contents links to it,
     * but it is not a chapter and must not consume a chapter number.
     */
    val isFrontMatter: Boolean = false
)

/** [EpubChapterSummary.hrefs], or just [EpubChapterSummary.href] when none were recorded. */
val EpubChapterSummary.allHrefs: List<String>
    get() = if (hrefs.isEmpty()) listOf(href) else hrefs

/** The documents after the first: what a loader has to append to the chapter's own file. */
val EpubChapterSummary.continuationHrefs: List<String>
    get() = allHrefs.drop(1).filter { it != href }

/**
 * The id [EpubParser] gives the first block of a continuation document inside the merged
 * chapter, so a table-of-contents entry that points at a continuation can scroll to where
 * that document begins. `ordinal` is the document's position in [allHrefs].
 */
fun continuationAnchorId(ordinal: Int): String = "lexi-doc-$ordinal"

data class ReaderSentence(
    val globalIndex: Int,
    val paragraphIndex: Int,
    val startInParagraph: Int,
    val endInParagraph: Int,
    val text: String
)

data class ReaderParagraph(
    val index: Int,
    val text: String,
    val isHeading: Boolean,
    val headingLevel: Int = 0,
    val sentences: List<ReaderSentence>,
    val editAnchor: ReaderParagraphEditAnchor? = null
)

data class EpubChapterContent(
    val index: Int,
    val title: String,
    val paragraphs: List<ReaderParagraph>,
    val sentences: List<ReaderSentence>,
    val plainText: String
)

data class EpubBookStructure(
    val title: String,
    val author: String,
    val language: String,
    val coverPath: String?,
    val chapters: List<EpubChapterSummary>
)
