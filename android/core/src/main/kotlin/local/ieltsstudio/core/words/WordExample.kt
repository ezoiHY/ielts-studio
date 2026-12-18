package local.ieltsstudio.core.words

import kotlinx.serialization.Serializable
import java.util.Locale

/** Ported from WordExamples.swift. Field names match the Swift Codable JSON. */
@Serializable
data class WordExample(
    val word: String,
    val sentence: String,
    val answer: String,
    val translation: String,
    val source: String = "内置例句",
    val transformationLabel: String? = null,
) {
    val fingerprint: String get() = tokens(sentence).joinToString(" ")
    val blank: String get() = blank(showInitial = true)

    fun blank(showInitial: Boolean): String {
        val pattern = Regex("\\b" + Regex.escape(answer) + "\\b", RegexOption.IGNORE_CASE)
        val fill = (if (showInitial) answer.take(1) else "") + "_______"
        return pattern.replace(sentence) { fill }
    }

    fun accepts(input: String, item: StudyWord): Boolean {
        val text = input.trim().lowercase(Locale.ROOT)
        if (item.accepts(answer)) return item.accepts(text)
        if (text == answer || variants[answer] == text || variants[text] == answer) return true
        if (item.alternate.isEmpty()) return false
        val suffix = ending(answer, item.word) ?: return false
        return ending(text, item.alternate) == suffix
    }

    fun valid(item: StudyWord): Boolean {
        val words = tokens(sentence)
        val matches = words.filter { isFamilyMember(it, item) }
        return word == item.word && matches == listOf(answer) && words.size in 6..32 &&
            sentence.length <= 210 && !sentence.contains("_") && !sentence.contains("\n") &&
            !sentence.contains("://") && blank != sentence && translation.length <= 120 &&
            han.containsMatchIn(translation)
    }

    fun similar(other: WordExample): Boolean {
        if (fingerprint == other.fingerprint) return true
        val a = tokens(sentence).toSet()
        val b = tokens(other.sentence).toSet()
        return a.intersect(b).size * 5 >= maxOf(1, minOf(a.size, b.size)) * 4
    }

    companion object {
        private val han = Regex("\\p{IsHan}")
        private val nonLetters = Regex("[^\\p{L}]+")
        private val variants = mapOf(
            "enrolment" to "enrollment", "urbanisation" to "urbanization",
            "curricula" to "curriculums", "biassed" to "biased",
        )

        fun tokens(text: String): List<String> =
            text.lowercase(Locale.ROOT).split(nonLetters).filter { it.isNotEmpty() }

        private fun ending(form: String, root: String): String? {
            if (root.isEmpty()) return null
            if (form == root) return ""
            val consonantY = root.endsWith("y") && root.length > 1 && root[root.length - 2] !in "aeiou"
            if (consonantY) {
                val base = root.dropLast(1)
                if (form == base + "ies") return "s"
                if (form == base + "ied") return "ed"
            } else {
                val es = listOf("s", "x", "z", "ch", "sh").any { root.endsWith(it) }
                if (form == root + (if (es) "es" else "s")) return "s"
                if (form == root + (if (root.endsWith("e")) "d" else "ed")) return "ed"
            }
            val stem = if (root.endsWith("e") && !root.endsWith("ee")) root.dropLast(1) else root
            if (form == stem + "ing") return "ing"
            return null
        }

        fun isFamilyMember(input: String, item: StudyWord): Boolean {
            val token = input.trim().lowercase(Locale.ROOT)
            if (token.isEmpty()) return false
            return ending(token, item.word) != null || ending(token, item.alternate) != null ||
                Words.families[item.word]?.any { it.answer == token || variants[it.answer] == token } == true
        }
    }
}
