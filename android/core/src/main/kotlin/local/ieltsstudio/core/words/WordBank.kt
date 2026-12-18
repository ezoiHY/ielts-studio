package local.ieltsstudio.core.words

import java.io.File
import java.util.Locale

/** Ported from WordBank.swift. */
data class StudyWord(
    val word: String,
    val meaning: String,
    val topic: String,
    val phrase: String,
    val phonetic: String,
    val alternate: String,
) {
    fun accepts(input: String): Boolean {
        val answer = input.trim().lowercase(Locale.ROOT)
        return answer.isNotEmpty() && (answer == word || answer == alternate)
    }

    val uses: List<WordUse> get() = WordFocus.uses(this)
    val recognitionOnly: Boolean get() = uses == listOf(WordUse.Recognition)
    val part: String get() = meaning.takeWhile { it.code < 128 && it.isLetter() }
    val firstMeaning: String
        get() = meaning.dropWhile { it.code < 128 && (it.isLetter() || it == '.' || it == ' ') }
            .takeWhile { it !in "，；、" }
}

/** Bundled independently from the synced questions and from the user's own notebook. */
class WordBank(tsv: String) {
    val entries: List<StudyWord>
    val byWord: Map<String, StudyWord>

    init {
        val index = LinkedHashMap<String, StudyWord>()
        for (line in tsv.split('\n')) {
            if (line.isEmpty()) continue
            val f = line.split('\t')
            if (f.size != 6 || f[0].isEmpty() || f[1].isEmpty() || index.containsKey(f[0])) continue
            index[f[0]] = StudyWord(f[0], f[1], f[2], f[3], f[4], if (f[5] == "-") "" else f[5])
        }
        byWord = index
        entries = index.values.toList()
    }

    fun search(term: String): List<StudyWord> {
        val q = term.lowercase(Locale.ROOT)
        val matches = mutableListOf<StudyWord>()
        val others = mutableListOf<StudyWord>()
        for (item in entries) {
            if (item.word.startsWith(q) || item.alternate.startsWith(q)) {
                matches += item
            } else if (item.word.contains(q) || item.alternate.contains(q) || item.meaning.contains(q) ||
                item.phrase.lowercase(Locale.ROOT).contains(q) || item.topic.contains(q)
            ) {
                others += item
            }
        }
        return matches.sortedWith(compareBy<StudyWord>({ it.word.length }, { it.word })) + others
    }
}

/** Reads one of the shared WordBank files, by name without the `.tsv` extension. */
fun interface TextSource {
    fun read(name: String): String

    companion object {
        fun directory(dir: File) = TextSource { name ->
            File(dir, "$name.tsv").takeIf { it.exists() }?.readText() ?: ""
        }
    }
}

/**
 * The bundled content, loaded once. Mirrors the Swift statics
 * (`WordBank.shared`, `WordFocus.guides`, `WordExample.bundled` and `families`).
 */
object Words {
    class Guide(val paraphrase: String, val chunks: String)

    @Volatile private var loaded = false
    lateinit var bank: WordBank
        private set
    lateinit var guides: Map<String, Guide>
        private set
    lateinit var bundled: Map<String, List<WordExample>>
        private set
    lateinit var families: Map<String, List<WordExample>>
        private set

    @Synchronized
    fun load(source: TextSource, force: Boolean = false) {
        if (loaded && !force) return
        bank = WordBank(source.read("IELTS"))
        guides = source.read("Focus").split('\n').mapNotNull { line ->
            val f = line.split('\t').filter { it.isNotEmpty() }
            if (f.size == 3) f[0] to Guide(f[1], f[2]) else null
        }.toMap()
        bundled = examples(source.read("Examples"), family = false)
        families = examples(source.read("Families"), family = true)
        loaded = true
    }

    private fun examples(text: String, family: Boolean): Map<String, List<WordExample>> =
        text.split('\n').mapNotNull { line ->
            val f = line.split('\t').filter { it.isNotEmpty() }
            if (f.size != (if (family) 5 else 4)) return@mapNotNull null
            WordExample(word = f[0], sentence = f[2], answer = f[1], translation = f[3],
                transformationLabel = if (family) f[4] else null)
        }.groupBy { it.word }
}
