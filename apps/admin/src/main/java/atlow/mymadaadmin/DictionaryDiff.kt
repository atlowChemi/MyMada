package atlow.mymadaadmin

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import java.text.BreakIterator
import java.util.BitSet

private val removed = SpanStyle(color = Color(0xff9b1c1c), background = Color(0xffffe4e4),
    textDecoration = TextDecoration.LineThrough)
private val added = SpanStyle(color = Color(0xff075c32), background = Color(0xffd9f7e5),
    textDecoration = TextDecoration.Underline)

private fun words(text: String) = buildList {
    val breaks = BreakIterator.getWordInstance().apply { setText(text) }
    var start = breaks.first()
    var end = breaks.next()
    while (end != BreakIterator.DONE) {
        add(text.substring(start, end))
        start = end
        end = breaks.next()
    }
}

internal fun dictionaryDiff(before: String, after: String): AnnotatedString {
    if (before == after) return AnnotatedString(after)
    val old = words(before)
    val new = words(after)
    // Longest common subsequence: one score row and one direction bit per token pair.
    val drop = BitSet(old.size * new.size)
    val scores = IntArray(new.size + 1)
    for (i in old.indices.reversed()) {
        var diagonal = 0
        for (j in new.indices.reversed()) {
            val below = scores[j]
            if (old[i] == new[j]) scores[j] = diagonal + 1
            else if (below >= scores[j + 1]) drop.set(i * new.size + j)
            else scores[j] = scores[j + 1]
            diagonal = below
        }
    }
    return buildAnnotatedString {
        var i = 0
        var j = 0
        while (i < old.size || j < new.size) {
            if (i < old.size && j < new.size && old[i] == new[j]) {
                append(new[j++])
                i++
                continue
            }
            val startOld = i
            val startNew = j
            while (i < old.size || j < new.size) {
                if (i < old.size && j < new.size && old[i] == new[j]) break
                if (j == new.size || (i < old.size && drop[i * new.size + j])) i++ else j++
            }
            if (i > startOld) withStyle(removed) { for (k in startOld until i) append(old[k]) }
            if (i > startOld && j > startNew) append(' ')
            if (j > startNew) withStyle(added) { for (k in startNew until j) append(new[k]) }
        }
    }
}
