package com.example.util

/**
 * Natural order for chapter files, book titles and author names.
 *
 * A plain string sort puts "Chapter-10" before "Chapter-2" and "Book 100" before "Book 2",
 * which matters here more than it looks: the chapter order on S14's step 2 is the order the
 * M4B is compiled in, and the same order feeds the read-along sync map. A 433-chapter book
 * sorted lexicographically produces an audiobook whose chapters are in the wrong order and
 * a map that aligns text to the wrong audio.
 *
 * Digit runs compare as numbers; everything else compares case-insensitively. Comparison is
 * consistent with equality, so it is safe as a `Comparator`.
 */
object NaturalOrder : Comparator<String> {

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var endA = i
                while (endA < a.length && a[endA].isDigit()) endA++
                var endB = j
                while (endB < b.length && b[endB].isDigit()) endB++
                // Leading zeros are not significant: "007" and "7" are the same number.
                val numA = a.substring(i, endA).trimStart('0')
                val numB = b.substring(j, endB).trimStart('0')
                if (numA.length != numB.length) return numA.length - numB.length
                val byValue = numA.compareTo(numB)
                if (byValue != 0) return byValue
                i = endA
                j = endB
            } else {
                val lowerA = ca.lowercaseChar()
                val lowerB = cb.lowercaseChar()
                if (lowerA != lowerB) return lowerA.compareTo(lowerB)
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}

/** Sorts by [selector] in natural order, e.g. `files.sortedNaturallyBy { it.name }`. */
fun <T> Iterable<T>.sortedNaturallyBy(selector: (T) -> String): List<T> =
    sortedWith(compareBy(NaturalOrder, selector))
