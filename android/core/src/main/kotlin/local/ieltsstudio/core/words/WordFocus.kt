package local.ieltsstudio.core.words

/** Practice suggestions, independent of the publisher's topic and the user's FSRS state. Ported from WordFocus.swift. */
enum class WordUse(val label: String) {
    Listening("听力必拼"), Production("写作口语"), Reading("阅读高频"), Recognition("阅读识别")
}

object WordFocus {
    private fun words(s: String): Set<String> = s.split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

    private val listening = words("""
        address environment government committee business restaurant passport telephone postcode
        museum library registration register timetable equipment material appointment delay taxi
        station bicycle membership fee training certificate payment application medicine entrance
        maintenance schedule conference
        """)
    private val production = words("""
        environment government education address significant impact influence decrease benefit argue
        solution employment opportunity contribute development economic effective individual challenge
        transport technology adapt adopt affect effect promote support maintain investment public health
        global essential resource access community issue factor communication convenient scholarship
        feedback compulsory literacy vocational qualification curriculum
        """)
    private val recognition = words("""
        reptile latitude longitude mammal molecule geology sediment glacier fossil volcano insect
        bacteria bacterium organism comet amphibian parasite skeleton enzyme telescope hydrogen nitrogen
        eagle crocodile kangaroo butterfly mosquito zoology crater astronomy ore planetarium microbe
        microbiology lava aquatic fossils
        """)

    fun uses(item: StudyWord): List<WordUse> {
        if (item.word in recognition) return listOf(WordUse.Recognition)
        val roles = mutableListOf<WordUse>()
        if (item.topic in listOf("住宿与出行", "教育与校园") || item.word in listening) roles += WordUse.Listening
        if (item.topic in listOf("研究与论证", "环境与资源", "数据与趋势", "社会与经济") || item.word in production) {
            roles += WordUse.Production
        }
        if (roles.isEmpty() || item.topic in listOf("研究与论证", "环境与资源")) roles += WordUse.Reading
        return roles
    }

    /** A word can collide on form, meaning, or both. Only new words are separated. */
    val groups: Map<String, Set<String>> by lazy {
        val result = mutableMapOf<String, MutableSet<String>>()
        for (line in listOf(
            "decline decrease diminish deteriorate drop fall shrink", "expand surge",
            "adapt adopt adept", "affect effect", "complement compliment", "access accessible excess assess",
            "economic economical economy", "emigrate migrate migration", "emit emission",
            "employment employee employer", "analyse analysis analytical", "conserve conservation preserve",
            "sustain sustainable sustainability", "consume consumption consumer", "fossil fossils",
            "allocate distribute distribution", "assumption hypothesis", "proportion ratio percentage",
            "accurate precise", "compulsory mandatory obligatory", "temporary permanent",
            "policy political", "benefit merit", "significant considerable substantial", "environment environmental",
            "efficient effective efficiency", "sensitive sensible", "bacteria bacterium",
            "adapt adjust modify", "assure insure insurance", "survey questionnaire",
            "scarce scarcity shortage", "accommodation accommodate", "verify confirm", "observe observation",
            "alternative option choice", "stationery stationary", "cost expenditure",
            "historic historical", "classic classical", "latitude longitude", "register registration",
        )) {
            val set = words(line)
            for (word in set) result.getOrPut(word) { mutableSetOf() }.addAll(set - word)
        }
        result
    }

    fun newWords(
        bank: WordBank, learned: Set<String>, today: Set<String>, limit: Int,
        preferred: List<String> = emptyList(),
    ): List<String> {
        val blocked = mutableSetOf<String>()
        val meanings = mutableSetOf<String>()
        val output = mutableListOf<String>()
        fun reserve(key: String) {
            blocked += key
            blocked += groups[key].orEmpty()
            bank.byWord[key]?.let { meanings += it.firstMeaning }
        }
        for (key in today) reserve(key)
        fun consider(entry: StudyWord) {
            if (entry.word in learned || entry.word in blocked || entry.firstMeaning in meanings) return
            output += entry.word
            reserve(entry.word)
        }
        for (key in preferred) {
            if (output.size >= limit) return output
            bank.byWord[key]?.let(::consider)
        }
        for (entry in bank.entries) {
            if (output.size >= limit) break
            consider(entry)
        }
        return output
    }

    fun choices(item: StudyWord, bank: WordBank = Words.bank): List<String> {
        val picks = mutableListOf(item.word)
        val used = mutableSetOf(item.firstMeaning)
        val related = groups[item.word].orEmpty()
        // Prefer similar parts of speech and topics, excluding near synonyms.
        val pool = bank.entries.filter { it.topic == item.topic && it.part == item.part }
        for (candidates in listOf(pool, bank.entries.filter { it.part == item.part }, bank.entries)) {
            for (other in candidates.shuffled()) {
                if (other.word in related) continue
                if (!used.add(other.firstMeaning)) continue
                picks += other.word
                if (picks.size == 4) return picks.shuffled()
            }
        }
        return picks.shuffled()
    }

    private fun thirds(word: String): List<String> = (word.indices step 3).map { word.drop(it).take(3) }

    fun spellingHint(item: StudyWord): String {
        val chunks = Words.guides[item.word]?.chunks ?: thirds(item.word).joinToString("·")
        return chunks.split('·').filter { it.isNotEmpty() }.joinToString(" · ") { chunk ->
            chunk.take(1) + "_".repeat(chunk.length - 1)
        }
    }

    fun tip(item: StudyWord, skill: WordSkill): String {
        if (skill == WordSkill.spelling) {
            Words.guides[item.word]?.chunks?.let { return "分段记忆   $it" }
            val pairs = item.word.zipWithNext().filter { it.first == it.second }.map { "${it.first}${it.second}" }
            if (pairs.isNotEmpty()) return "注意双写   " + pairs.joinToString(" · ")
            return "分段记忆   " + thirds(item.word).joinToString(" · ")
        }
        if (skill == WordSkill.form) {
            Words.families[item.word]?.firstOrNull()?.let { form ->
                return "${item.word} → ${form.answer}（${form.transformationLabel ?: "词形"}）"
            }
        }
        if (skill == WordSkill.listening && item.phonetic.isNotEmpty()) return "再听一次，跟读  /${item.phonetic}/"
        val other = groups[item.word]?.sorted()?.firstNotNullOfOrNull { Words.bank.byWord[it] }
        if (other != null) {
            return "对比   ${item.word}  ${item.firstMeaning}   ·   ${other.word}  ${other.firstMeaning}"
        }
        return if (item.phrase.isEmpty()) Words.guides[item.word]?.paraphrase.orEmpty() else "常用搭配   " + item.phrase
    }
}
