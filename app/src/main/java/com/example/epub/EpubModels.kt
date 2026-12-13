package com.example.epub

data class EpubIndexedMetadata(
    val title: String,
    val author: String,
    val language: String,
    val coverPath: String?,
    val chapterCount: Int
)

data class EpubChapterSummary(
    val index: Int,
    val title: String,
    val href: String,
    val wordCount: Int = 0,
    val estimatedMinutes: Int = 1,
    /**
     * A document before the story starts — cover, information, synopsis, table of contents.
     *
     * It stays in the list, because it is part of the book and the table of contents links to it,
     * but it is not a chapter and must not consume a chapter number.
     */
    val isFrontMatter: Boolean = false,
    /**
     * A document that continues the chapter before it rather than starting a new one. Converters
     * split long chapters into `-part1` / `-part2` / `-scare_1` files, and counting each as its own
     * chapter turned a 406-chapter novel into a 692-chapter one.
     */
    val continuesChapter: Boolean = false
)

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
    val sentences: List<ReaderSentence>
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
