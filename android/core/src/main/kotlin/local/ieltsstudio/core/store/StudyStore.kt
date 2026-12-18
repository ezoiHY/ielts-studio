package local.ieltsstudio.core.store

import androidx.sqlite.SQLiteDriver
import local.ieltsstudio.core.Days
import local.ieltsstudio.core.Epoch
import local.ieltsstudio.core.now
import local.ieltsstudio.core.words.RoundCard
import local.ieltsstudio.core.words.RoundDashboard
import local.ieltsstudio.core.words.RoundScore
import local.ieltsstudio.core.words.StudyWord
import local.ieltsstudio.core.words.VocabGrade
import local.ieltsstudio.core.words.VocabReviewMode
import local.ieltsstudio.core.words.WordBank
import local.ieltsstudio.core.words.WordDay
import local.ieltsstudio.core.words.WordExample
import local.ieltsstudio.core.words.WordExercise
import local.ieltsstudio.core.words.WordFocus
import local.ieltsstudio.core.words.WordMastery
import local.ieltsstudio.core.words.WordMemory
import local.ieltsstudio.core.words.WordPace
import local.ieltsstudio.core.words.WordPlan
import local.ieltsstudio.core.words.WordRound
import local.ieltsstudio.core.words.WordSkill
import local.ieltsstudio.core.words.WordStage
import local.ieltsstudio.core.words.Words
import local.ieltsstudio.core.words.assessedSkill
import local.ieltsstudio.core.words.practiceCard
import local.ieltsstudio.core.words.roundCards
import local.ieltsstudio.core.words.studyJson
import local.ieltsstudio.core.words.task
import kotlin.math.max
import kotlin.math.min

/**
 * The learner's records, kept apart from the question bank. Ported from StudyStore.swift and its
 * word extensions. The schema is identical to the Mac app's study.db, so a database file opens on
 * either platform and records from both can later be merged row by row.
 *
 * @param dictionary Extra example sentences for a word. The Mac app reads the system dictionary here.
 */
class StudyStore(
    val db: SqlDb,
    private val dictionary: (StudyWord) -> List<WordExample> = { emptyList() },
) : AutoCloseable {

    init {
        db.executeScript(SCHEMA)
        // Columns added after release: fails harmlessly when the column already exists.
        runCatching { db.execute("ALTER TABLE speaking_sessions ADD COLUMN topics TEXT") }
    }

    override fun close() = db.close()

    // region Grading (StudyStore+DailyWords.swift)

    /** A single append stores both the event and its resulting FSRS state. */
    fun gradeWord(
        word: String, previous: WordMemory?, grade: VocabGrade, mode: VocabReviewMode,
        seconds: Double, at: Epoch = now(),
    ): WordMemory {
        val next = WordMemory.next(previous, grade, at)
        val change = wordGradeChange(word, previous, grade, mode.name, seconds, at, next)
        if (db.execute(change.sql, change.values) != 1) throw StoreException("学习进度已更新，请返回后继续")
        return next
    }

    fun wordGradeChange(
        word: String, previous: WordMemory?, grade: VocabGrade, mode: String,
        seconds: Double, at: Epoch, next: WordMemory,
    ) = Change(
        """
        INSERT INTO word_reviews(word,at,grade,mode,seconds,fresh,stability,difficulty,due)
        SELECT ?1,?2,?3,?4,?5,?6,?7,?8,?9
        WHERE (SELECT at FROM word_reviews WHERE word=?1 ORDER BY id DESC LIMIT 1) IS ?10
        """.trimIndent(),
        listOf(word, at, grade.raw, mode, min(360.0, max(0.0, seconds)), previous == null,
            next.stability, next.difficulty, next.due, previous?.reviewed),
    )

    fun wordDay(
        minutes: Int, exam: Epoch? = null, on: Epoch = now(), start: Boolean = false,
        bank: WordBank = Words.bank,
    ): WordDay {
        val date = on
        val today = Days.startOfDay(date)
        val week = Days.adding(-7, today)
        if (bank.entries.isEmpty()) throw StoreException("未找到内置词库，请重新安装应用")

        val latest = db.query(
            """
            SELECT word,at,stability,difficulty,due FROM word_reviews
            WHERE id IN (SELECT MAX(id) FROM word_reviews GROUP BY word)
            """.trimIndent()
        )
        val memory = LinkedHashMap<String, WordMemory>()
        for (row in latest) {
            val key = row.string("word") ?: continue
            if (bank.byWord[key] == null) continue
            memory[key] = WordMemory(
                row.double("at") ?: continue, row.double("stability") ?: continue,
                row.double("difficulty") ?: continue, row.double("due") ?: continue,
            )
        }
        val due = memory.mapNotNull { (key, state) ->
            if (state.due > date) return@mapNotNull null
            val days = state.days(date)
            Triple(key, if (days == 0) 0.0 else state.retrievability(days), state.due)
        }.sortedWith(compareBy({ it.second }, { it.third }, { it.first })).map { it.first }
        val fresh = bank.entries.asSequence().map { it.word }.filter { memory[it] == null }
        val recent = db.query(
            "SELECT word,at,grade,mode,seconds,fresh FROM word_reviews WHERE at>=? AND at<=? ORDER BY at,id",
            listOf(week, date),
        )
        val studied = mutableListOf<String>()
        val spelled = mutableSetOf<String>()
        val byDay = mutableMapOf<Epoch, MutableSet<String>>()
        val pace = WordPace()
        for (row in recent) {
            val key = row.string("word") ?: continue
            if (bank.byWord[key] == null) continue
            val stamp = row.double("at") ?: continue
            val day = Days.startOfDay(stamp)
            if (day == today && row.string("mode") == "spell") spelled += key
            if (!byDay.getOrPut(day) { mutableSetOf() }.add(key)) continue
            if (day == today) {
                studied += key
                continue
            }
            val seconds = row.double("seconds") ?: 0.0
            if (row.int("fresh") == 1) {
                if (seconds >= 1) pace.newSeconds += seconds
            } else {
                pace.reviews += 1
                if (row.int("grade") != VocabGrade.Again.raw) pace.recalled += 1
                if (seconds >= 1) pace.reviewSeconds += seconds
            }
        }
        val saved = db.query("SELECT day,plan FROM word_plans WHERE day>=? AND day<=? ORDER BY day DESC", listOf(week, today))
        var frozen: WordPlan? = null
        val completion = mutableListOf<Double>()
        for (row in saved) {
            val day = row.double("day") ?: continue
            val plan = decodePlan(row.string("plan")) ?: continue
            if (plan.words.isEmpty()) continue
            if (day == today) {
                if (plan.words.all { bank.byWord[it] != null }) frozen = plan
            } else if (completion.size < 3) {
                val finished = byDay[day].orEmpty().intersect(plan.words.toSet()).size
                completion += finished.toDouble() / plan.words.size
            }
        }
        if (completion.isNotEmpty()) pace.recentCompletion = completion.sum() / completion.size
        val daysLeft = exam?.let { Days.between(today, it) }
        val candidates = fresh.take(40).toList()
        // A change of minutes is an explicit replan. Completed words stay in the goal.
        val budget = min(60, max(1, minutes))
        val plan: WordPlan
        if (frozen != null && frozen.minutes == budget) {
            plan = frozen
        } else {
            val completed = byDay[today].orEmpty()
            val old = frozen?.words?.filter { it in completed }.orEmpty()
            val firsts = recent.filter { (it.double("at") ?: 0.0) >= today && it.int("fresh") == 1 }
                .mapNotNull { it.string("word") }.toSet()
            plan = pace.plan(budget, due.filter { it !in completed }, candidates, daysLeft, old, old.count { it in firsts })
            if (start && plan.words.isNotEmpty()) {
                db.execute("INSERT OR REPLACE INTO word_plans(day,plan) VALUES(?,?)",
                    listOf(today, studyJson.encodeToString(WordPlan.serializer(), plan)))
            }
        }
        val nextReview = memory.values.map { it.due }.filter { it > date }.minOrNull()
        return WordDay(today, plan, pace, memory, studied, spelled, due, nextReview, candidates.take(5))
    }

    private fun decodePlan(raw: String?): WordPlan? =
        raw?.let { runCatching { studyJson.decodeFromString(WordPlan.serializer(), it) }.getOrNull() }

    // endregion

    // region Mastery (StudyStore+WordMastery.swift)

    /** Derive profiles from the event log. A combined FSRS grade must never be treated as an additional test. */
    fun wordMastery(on: Epoch): Map<String, WordMastery> {
        val rows = db.query(
            """
            SELECT s.word,s.at,s.grade,s.phase,d.exercise,d.skill,s.rowid AS sequence
            FROM word_steps s LEFT JOIN word_skill_steps d USING(round_id,step)
            WHERE s.at<=? AND s.grade>=0 AND s.phase NOT IN ('retry','retryContext')
            UNION ALL
            SELECT r.word,r.at,r.grade,NULL,
              CASE r.mode WHEN 'spell' THEN 'dictation' WHEN 'recall' THEN 'meaning' WHEN 'context' THEN 'initial' END,
              NULL,r.id
            FROM word_reviews r WHERE r.at<=? AND NOT EXISTS
              (SELECT 1 FROM word_steps s WHERE s.word=r.word AND s.at=r.at)
            ORDER BY at,sequence
            """.trimIndent(),
            listOf(on, on),
        )
        val result = LinkedHashMap<String, WordMastery>()
        for (row in rows) {
            val key = row.string("word") ?: continue
            if (Words.bank.byWord[key] == null) continue
            val grade = row.int("grade") ?: continue
            val stamp = row.double("at") ?: continue
            val task = WordExercise.of(row.string("exercise"))
                ?: WordStage.of(row.string("phase"))?.let { WordExercise.original(it) } ?: continue
            val skill = WordSkill.entries.firstOrNull { it.name == row.string("skill") } ?: task.skill
            result.getOrPut(key) { WordMastery(key) }.record(task, skill, grade, stamp)
        }
        return result
    }

    // endregion

    // region Rounds (StudyStore+WordRounds.swift)

    private val conflict = "本轮已在另一处更新，请返回后继续。"

    private fun previousRound(): WordRound? {
        val raw = db.query("SELECT state FROM word_rounds ORDER BY rowid DESC LIMIT 1").firstOrNull()?.string("state")
            ?: return null
        return runCatching { WordRound.decode(raw) }.getOrElse { throw StoreException("无法读取背词进度", it) }
    }

    fun roundDashboard(exam: Epoch? = null, on: Epoch = now(), focusOnly: Boolean = false): RoundDashboard {
        val now = on
        val today = Days.startOfDay(now)
        // Honour a completed plan on the day a user upgrades, without inventing a round.
        val legacy = decodePlan(db.query("SELECT plan FROM word_plans WHERE day=?", listOf(today)).firstOrNull()?.string("plan"))
        val day = wordDay(legacy?.minutes ?: 6, on = now)
        val mastery = wordMastery(now)
        val last = previousRound()
        val count = db.scalarInt(
            """
            SELECT (SELECT COUNT(*) FROM word_rounds WHERE finished BETWEEN ?1 AND ?2)
                 + (SELECT COUNT(*) FROM word_use_rounds WHERE finished BETWEEN ?1 AND ?2)
            """.trimIndent(),
            listOf(today, now),
        ) ?: 0
        val rows = db.query(
            """
            SELECT word,phase,grade,seconds,at,skill FROM word_steps s LEFT JOIN word_skill_steps USING(round_id,step)
            WHERE at>=? AND at<=? ORDER BY at,s.rowid
            """.trimIndent(),
            listOf(today, now),
        )
        val spelling = RoundScore()
        val context = RoundScore()
        var total = 0.0
        val tested = mutableSetOf<String>()
        val fresh = mutableSetOf<String>()
        val reviewed = mutableSetOf<String>()
        // Applied practice counts towards daily time and the one-round goal, but
        // seeing a word in a story must not advance its independent FSRS schedule.
        val applied = db.query("SELECT words,seconds FROM word_use_steps WHERE at BETWEEN ? AND ?", listOf(today, now))
        val appliedWords = mutableSetOf<String>()
        for (row in applied) {
            total += row.double("seconds") ?: 0.0
            val words = (row.string("words") ?: "").split(' ').filter { it.isNotEmpty() }
            appliedWords += words
            reviewed += words.filter { day.memory[it] != null }
        }
        val pace = day.pace.copyDeep()
        if (legacy != null) {
            // Keep the old day's time and spelling results. Passes in this build have
            // their own step log, so never count their combined FSRS record again.
            val old = db.query(
                """
                SELECT mode,grade,seconds FROM word_reviews r WHERE at>=? AND at<=?
                AND NOT EXISTS (SELECT 1 FROM word_steps s WHERE s.at=r.at AND s.word=r.word)
                """.trimIndent(),
                listOf(today, now),
            )
            for (row in old) {
                total += row.double("seconds") ?: 0.0
                val grade = row.int("grade")
                if (row.string("mode") == "spell" && grade != null) spelling.record(grade)
            }
        }
        for (row in rows) {
            val key = row.string("word") ?: continue
            val stage = WordStage.of(row.string("phase")) ?: continue
            val grade = row.int("grade") ?: continue
            val seconds = row.double("seconds") ?: 0.0
            total += seconds
            if (stage == WordStage.cloze) fresh += key
            if (grade < 0 || stage.retrying || stage == WordStage.look) continue
            if (!stage.isNew) {
                reviewed += key
                tested += key
            }
            val skill = WordSkill.entries.firstOrNull { it.name == row.string("skill") } ?: WordExercise.original(stage).skill
            if (skill == WordSkill.context) context.record(grade)
            if (skill == WordSkill.spelling) spelling.record(grade)
            if ((stage == WordStage.review || stage == WordStage.dueContext) && seconds >= 1) pace.reviewSeconds += seconds
        }
        val firsts = db.query("SELECT word,seconds FROM word_reviews WHERE fresh=1 AND at>=? AND at<=?", listOf(today, now))
        for (row in firsts) {
            val word = row.string("word") ?: continue
            val seconds = row.double("seconds")
            if (word in fresh && seconds != null && seconds > 1) pace.newSeconds += seconds
            fresh += word
        }
        reviewed += day.studied.toSet() - fresh
        reviewed -= fresh
        val outstanding = db.query(
            """
            SELECT s.word, EXISTS(SELECT 1 FROM word_sentences e WHERE e.word=s.word AND e.used IS NULL) ready
            FROM word_steps s
            WHERE s.grade=-1 AND s.phase='cloze'
            AND NOT EXISTS (SELECT 1 FROM word_steps x WHERE x.word=s.word AND x.phase IN ('supplement','contextReview','dueContext')
                AND x.grade>=0 AND x.rowid>s.rowid) GROUP BY s.word ORDER BY MIN(s.at)
            """.trimIndent()
        )
        val pending = outstanding.mapNotNull { it.string("word") }
        val checks = mutableListOf<RoundCard>()
        val due = day.due.toSet()
        val weak = mastery.values.filter { day.memory[it.word] != null && it.focus != null }.sortedWith(
            compareBy<WordMastery>({ !it.stubborn }, { it.word !in due }, { -it.misses }, { it.last }, { it.word })
        )

        fun adaptive(key: String): RoundCard {
            val item = Words.bank.byWord[key] ?: return RoundCard(key, WordStage.review)
            val profile = mastery[key] ?: WordMastery(key)
            var task = profile.next(item)
            if (key in pending && profile.focus == null) task = if (item.recognitionOnly) WordExercise.reading else WordExercise.initial
            return practiceCard(item, task, key in due, profile.stubborn)
        }

        for (row in outstanding) {
            if (row.int("ready") != 1) continue
            val key = row.string("word") ?: continue
            if (key in due || Words.bank.byWord[key] == null) continue
            val readingOnly = Words.bank.byWord[key]?.recognitionOnly == true
            checks += RoundCard(key, WordStage.supplement, exercise = if (readingOnly) WordExercise.reading else null)
            if (checks.size >= 3) break
        }
        var refreshAt = day.nextReview
        // Do not let rapid repeats promote a word straight after seeing the answer.
        val focusWords = weak.filter { profile ->
            val ready = profile.last + 600
            if (profile.word in due || now >= ready) return@filter true
            refreshAt = min(refreshAt ?: ready, ready)
            false
        }.take(12)
        for (key in day.studied) {
            if (key in tested || key in due || key in pending) continue
            val state = day.memory[key] ?: continue
            if (state.due <= now) continue
            val probeAt = state.reviewed + 3600
            if (probeAt > now) {
                refreshAt = min(refreshAt ?: probeAt, probeAt)
            } else if (checks.size < 4) {
                val contextReady = now - state.reviewed >= 3 * 3600 &&
                    (Words.bundled[key] != null || runCatching { cachedExamples(key, available = true).isNotEmpty() }.getOrDefault(false))
                if (mastery[key]?.focus != null || Words.bank.byWord[key]?.recognitionOnly == true) {
                    checks += adaptive(key)
                } else if (!contextReady && mastery[key]?.passed?.contains(WordExercise.listening) != true) {
                    checks += RoundCard(key, WordStage.probe, exercise = WordExercise.listening)
                } else {
                    checks += RoundCard(key, if (contextReady) WordStage.contextReview else WordStage.probe)
                }
            }
        }
        val studied = day.studied.toSet() + rows.mapNotNull { it.string("word") } + due
        val missedInUse = recentUseMisses(now)
        val unseen = WordFocus.newWords(Words.bank, day.memory.keys, studied, 12, missedInUse)
        val daysLeft = exam?.let { Days.between(today, it) }
        val resuming = last?.current != null
        val round = when {
            last != null && resuming -> last
            last != null && last.queue.isNotEmpty() -> WordRound(queue = last.queue.toMutableList(), partial = last.copy().partial)
            focusOnly -> WordRound(queue = focusWords.map { adaptive(it.word) }.toMutableList())
            else -> {
                val stubborn = weak.filter { it.stubborn }.map { it.word }.toSet()
                val priority = stubborn + missedInUse
                val dueOrder = day.due.filter { it in priority } + day.due.filter { it !in priority }
                val cards = pace.roundCards(dueOrder, checks, unseen, count, daysLeft, spelling).toMutableList()
                for (i in cards.indices) if (cards[i].stage == WordStage.review) cards[i] = adaptive(cards[i].word)
                WordRound(queue = cards)
            }
        }
        val selected = round.queue.map { it.word }.toSet()
        return RoundDashboard(
            day = day, mastery = mastery, weak = weak,
            focusCount = if (last?.queue?.isEmpty() == false) 0 else focusWords.size,
            round = round, resuming = resuming, count = count, activeTime = total, appliedWords = appliedWords.size,
            fresh = fresh.size, reviewed = reviewed.size, spelling = spelling, context = context,
            legacyComplete = legacy != null && day.complete, pending = pending,
            upcoming = unseen.filter { it !in selected }.take(4), refreshAt = refreshAt,
        )
    }

    fun openRound(dashboard: RoundDashboard): WordRound {
        if (!dashboard.available) throw StoreException("暂时没有可练习的词")
        previousRound()?.let { if (it.finished == null) return it }
        if (dashboard.resuming) throw StoreException(conflict)
        val round = dashboard.round
        db.execute("INSERT INTO word_rounds(id,version,state) VALUES(?,0,?)", listOf(round.id, round.encode()))
        return round
    }

    /** Persist the answer, exact cursor, sentence usage and (at most) one FSRS event atomically. */
    private fun saveRound(state: WordRound, changes: List<Change> = emptyList()): WordRound {
        val updated = state.copy()
        updated.version += 1
        val save = Change(
            "UPDATE word_rounds SET state=?, version=?, finished=? WHERE id=? AND version=? AND finished IS NULL",
            listOf(updated.encode(), updated.version, updated.finished, updated.id, state.version),
        )
        db.commitChanges(listOf(save) + changes, conflict)
        return updated
    }

    /**
     * Save the time spent and hint use on the visible card. Returns the saved round: on Android the
     * session keeps going after the app returns from the background, so it must continue from this version.
     */
    fun checkpoint(state: WordRound, seconds: Double, hint: Boolean): WordRound {
        if (state.current == null) return state
        val round = state.copy()
        round.queue[0] = round.queue[0].copy(spent = seconds, hint = hint)
        return saveRound(round)
    }

    /** Pin a sentence while the learner is answering it, even across an app restart. */
    fun prepareCard(state: WordRound): WordRound {
        var card = state.current ?: return state
        val item = Words.bank.byWord[card.word] ?: return state
        if (card.stage.isSentence && card.example == null) {
            val example = nextExample(item, form = card.task == WordExercise.form)
            if (example != null) {
                card = card.copy(example = example)
                // Never score a base-form fallback as evidence of inflection ability.
                if (card.task == WordExercise.form && item.accepts(example.answer)) card = card.copy(exercise = WordExercise.independent)
            } else if (card.stage != WordStage.cloze) {
                val fallback = when {
                    card.stage == WordStage.dueContext -> WordStage.review
                    card.stage.retrying -> WordStage.retry
                    else -> WordStage.probe
                }
                val original = card
                card = RoundCard(item.word, fallback, intensive = original.intensive)
                val form = Words.families[item.word]?.firstOrNull()
                if (item.recognitionOnly) {
                    card = card.copy(exercise = WordExercise.meaning)
                } else if (original.task == WordExercise.form && form != null) {
                    // Keep testing the same skill without replaying a used sentence.
                    card = card.copy(exercise = WordExercise.form, transformation = form)
                } else {
                    val replacement = if (original.task == WordExercise.independent && Words.families[item.word] != null) {
                        nextExample(item, form = true)
                    } else null
                    if (replacement != null) {
                        card = original.copy(exercise = WordExercise.form, example = replacement)
                    } else if (original.task == WordExercise.independent && Words.guides[item.word] != null) {
                        card = card.copy(exercise = WordExercise.paraphrase)
                    }
                }
            } else {
                return state
            }
        }
        if (card.task.choice && card.options == null) card = card.copy(options = WordFocus.choices(item))
        if (card == state.current) return state
        val round = state.copy()
        round.queue[0] = card
        return saveRound(round)
    }

    fun recordRound(
        state: WordRound, grade: VocabGrade?, seconds: Double, memory: Map<String, WordMemory>,
        at: Epoch = now(), input: String = "",
    ): WordRound {
        val card = state.current
        if (card == null || !seconds.isFinite() || (grade == null) != (card.stage.isSentence && card.example == null)) {
            throw StoreException("当前题目已变化")
        }
        val time = max(0.0, seconds)
        val round = state.copy()
        val skill = grade?.let { card.assessedSkill(it, input) }
        val schedule = round.answer(grade, time, at, skill)
        val changes = mutableListOf(
            Change(
                "INSERT INTO word_steps(round_id,step,word,phase,at,seconds,grade) VALUES(?,?,?,?,?,?,?)",
                listOf(round.id, round.answered, card.word, card.stage.name, at, time, grade?.raw ?: -1),
            )
        )
        if (skill != null && !card.stage.retrying) {
            changes += Change(
                "INSERT INTO word_skill_steps(round_id,step,exercise,skill) VALUES(?,?,?,?)",
                listOf(round.id, round.answered, card.task.name, skill.name),
            )
        }
        card.example?.let {
            changes += Change("UPDATE word_sentences SET used=? WHERE fingerprint=? AND used IS NULL", listOf(at, it.fingerprint))
        }
        if (schedule != null) {
            val old = memory[card.word]
            val next = WordMemory.next(old, schedule.grade, at)
            changes += wordGradeChange(card.word, old, schedule.grade, schedule.mode, schedule.seconds, at, next)
        }
        return saveRound(round, changes)
    }

    /**
     * Targets missed in the last two finished context-practice rounds. Context practice is not on
     * Android yet, so nothing there can have been missed; this returns those words once it is ported.
     */
    fun recentUseMisses(@Suppress("UNUSED_PARAMETER") on: Epoch): List<String> = emptyList()

    // endregion

    // region Example sentences (WordExamples.swift)

    fun cachedExamples(word: String, available: Boolean = false): List<WordExample> {
        val rows = db.query(
            "SELECT * FROM word_sentences WHERE word=? " + (if (available) "AND used IS NULL " else "") + "ORDER BY rowid",
            listOf(word),
        )
        return rows.mapNotNull { row ->
            WordExample(
                word = word, sentence = row.string("sentence") ?: return@mapNotNull null,
                answer = row.string("answer") ?: return@mapNotNull null,
                translation = row.string("translation") ?: return@mapNotNull null,
                source = row.string("source") ?: return@mapNotNull null,
            )
        }
    }

    fun cacheExamples(examples: List<WordExample>): Int {
        var added = 0
        for (e in examples) {
            val item = Words.bank.byWord[e.word] ?: continue
            if (!e.valid(item) || cachedExamples(e.word).any { e.similar(it) }) continue
            added += db.execute(
                """
                INSERT OR IGNORE INTO word_sentences(fingerprint,word,sentence,answer,translation,source)
                VALUES (?,?,?,?,?,?)
                """.trimIndent(),
                listOf(e.fingerprint, e.word, e.sentence, e.answer, e.translation, e.source),
            )
        }
        return added
    }

    fun nextExample(item: StudyWord, form: Boolean = false): WordExample? {
        if (form) {
            cacheExamples(Words.families[item.word].orEmpty())
            cacheExamples(Words.bundled[item.word].orEmpty().filter { !item.accepts(it.answer) })
            cachedExamples(item.word, available = true).firstOrNull { !item.accepts(it.answer) }?.let { return it }
            if (Words.families[item.word] != null) return null
        }
        cachedExamples(item.word, available = true).firstOrNull()?.let { return it }
        cacheExamples(Words.bundled[item.word].orEmpty())
        cachedExamples(item.word, available = true).firstOrNull()?.let { return it }
        cacheExamples(dictionary(item))
        return cachedExamples(item.word, available = true).firstOrNull()
    }

    // endregion

    // region Activity (DailyActivity.swift)

    fun learningStreak(on: Epoch = now()): Int {
        val (start, end) = Days.interval(on)
        // Aggregate local calendar dates in SQLite instead of loading every practice event.
        val rows = db.query(
            """
            WITH events(at) AS (
                SELECT finished_at FROM attempts WHERE total>0
                UNION ALL SELECT day FROM writing_days
                UNION ALL SELECT updated_at FROM drafts WHERE done=1 AND words>0
                UNION ALL SELECT at FROM review_log
                UNION ALL SELECT at FROM vocab_log
                UNION ALL SELECT at FROM word_reviews
                UNION ALL SELECT at FROM word_steps
                UNION ALL SELECT at FROM word_use_steps
                UNION ALL SELECT at FROM spell_log
                UNION ALL SELECT at FROM dictation
                UNION ALL SELECT at FROM dictation_history
                UNION ALL $SPEAKING_ACTIVITY
                UNION ALL SELECT day FROM daily_warmups
                UNION ALL SELECT finished FROM daily_briefs WHERE finished IS NOT NULL
            )
            SELECT DISTINCT CAST(julianday(date(?1,'unixepoch','localtime')) -
                           julianday(date(CAST(at AS INTEGER),'unixepoch','localtime')) AS INTEGER) AS ago
            FROM events WHERE at<?2 ORDER BY ago
            """.trimIndent(),
            listOf(start, end),
        )
        val active = rows.mapNotNull { it.int("ago") }
        val first = active.firstOrNull() ?: return 0
        if (first != 0 && first != 1) return 0
        return active.withIndex().takeWhile { (index, ago) -> ago == first + index }.count()
    }

    // endregion

    companion object {
        fun open(driver: SQLiteDriver, path: String, dictionary: (StudyWord) -> List<WordExample> = { emptyList() }) =
            StudyStore(SqlDb(driver.open(path)), dictionary)

        // Opening a session or hearing only the examiner does not count as speaking.
        private const val SPEAKING_ACTIVITY = """
            SELECT started_at FROM speaking_sessions
            WHERE overall > 0 OR EXISTS (
                SELECT 1 FROM json_each(CASE WHEN json_valid(transcript) THEN transcript ELSE '[]' END) t
                WHERE CASE WHEN t.type='object' THEN
                    json_extract(t.value,'$.role')='candidate'
                    AND length(trim(json_extract(t.value,'$.text'),char(9,10,13,32)))>0
                END
            )
            """

        /** Same tables as the Mac app's StudyStore.init, one statement per entry. */
        val SCHEMA = listOf(
            "PRAGMA journal_mode=WAL",
            "CREATE TABLE IF NOT EXISTS word_plans(day REAL PRIMARY KEY, plan TEXT NOT NULL)",
            """CREATE TABLE IF NOT EXISTS word_reviews(
              id INTEGER PRIMARY KEY AUTOINCREMENT, word TEXT NOT NULL, at REAL NOT NULL,
              grade INTEGER NOT NULL, mode TEXT NOT NULL, seconds REAL NOT NULL, fresh INTEGER NOT NULL,
              stability REAL NOT NULL, difficulty REAL NOT NULL, due REAL NOT NULL)""",
            "CREATE INDEX IF NOT EXISTS word_reviews_word_id ON word_reviews(word,id DESC)",
            "CREATE INDEX IF NOT EXISTS word_reviews_at ON word_reviews(at)",
            "CREATE TABLE IF NOT EXISTS word_rounds(id TEXT PRIMARY KEY, version INTEGER NOT NULL, finished REAL, state TEXT NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS word_round_active ON word_rounds((1)) WHERE finished IS NULL",
            """CREATE TABLE IF NOT EXISTS word_steps(
              round_id TEXT NOT NULL, step INTEGER NOT NULL, word TEXT NOT NULL, phase TEXT NOT NULL,
              at REAL NOT NULL, seconds REAL NOT NULL, grade INTEGER NOT NULL, PRIMARY KEY(round_id,step))""",
            "CREATE INDEX IF NOT EXISTS word_steps_at ON word_steps(at)",
            "CREATE INDEX IF NOT EXISTS word_steps_word_phase ON word_steps(word,phase)",
            "CREATE INDEX IF NOT EXISTS word_steps_word_time ON word_steps(word,at)",
            """CREATE TABLE IF NOT EXISTS word_skill_steps(
              round_id TEXT NOT NULL, step INTEGER NOT NULL, exercise TEXT NOT NULL, skill TEXT NOT NULL,
              PRIMARY KEY(round_id,step), FOREIGN KEY(round_id,step) REFERENCES word_steps(round_id,step))""",
            """CREATE TABLE IF NOT EXISTS word_sentences(
              fingerprint TEXT PRIMARY KEY, word TEXT NOT NULL, sentence TEXT NOT NULL,
              answer TEXT NOT NULL, translation TEXT NOT NULL, source TEXT NOT NULL, used REAL)""",
            "CREATE INDEX IF NOT EXISTS word_sentences_word ON word_sentences(word,used)",
            "CREATE TABLE IF NOT EXISTS word_use_rounds(id TEXT PRIMARY KEY, version INTEGER NOT NULL, finished REAL, state TEXT NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS word_use_active ON word_use_rounds((1)) WHERE finished IS NULL",
            "CREATE INDEX IF NOT EXISTS word_use_finished ON word_use_rounds(finished)",
            """CREATE TABLE IF NOT EXISTS word_use_steps(
              round_id TEXT NOT NULL, step INTEGER NOT NULL, at REAL NOT NULL, seconds REAL NOT NULL,
              words TEXT NOT NULL, PRIMARY KEY(round_id,step))""",
            "CREATE INDEX IF NOT EXISTS word_use_at ON word_use_steps(at)",
            "CREATE TABLE IF NOT EXISTS daily_warmups(day REAL PRIMARY KEY, answers TEXT NOT NULL, score INTEGER NOT NULL)",
            """CREATE TABLE IF NOT EXISTS daily_briefs(
              id TEXT PRIMARY KEY, subject TEXT NOT NULL, minutes INTEGER NOT NULL,
              state TEXT NOT NULL, version INTEGER NOT NULL, finished REAL)""",
            "CREATE INDEX IF NOT EXISTS daily_brief_time ON daily_briefs(finished)",
            "CREATE UNIQUE INDEX IF NOT EXISTS daily_brief_draft ON daily_briefs(subject,minutes) WHERE finished IS NULL",
            """CREATE TABLE IF NOT EXISTS brief_pool(
              fingerprint TEXT PRIMARY KEY, subject TEXT NOT NULL, focus TEXT NOT NULL,
              prompt TEXT NOT NULL, created REAL NOT NULL, used_by TEXT)""",
            "CREATE INDEX IF NOT EXISTS brief_ready ON brief_pool(subject,focus,created) WHERE used_by IS NULL",
            "CREATE TABLE IF NOT EXISTS coach_reports(provider TEXT, days INTEGER, summary TEXT, report TEXT, at REAL, PRIMARY KEY(provider,days))",
            """CREATE TABLE IF NOT EXISTS attempts(
              id TEXT PRIMARY KEY, unit_id TEXT, channel TEXT, title TEXT, started_at REAL, finished_at REAL,
              duration INTEGER, correct INTEGER, total INTEGER)""",
            "CREATE TABLE IF NOT EXISTS retests(attempt_id TEXT PRIMARY KEY, previous_correct INTEGER, previous_total INTEGER, days INTEGER, repeated INTEGER)",
            "CREATE TABLE IF NOT EXISTS writing_days(unit_id TEXT, day REAL, PRIMARY KEY(unit_id,day))",
            """CREATE TABLE IF NOT EXISTS responses(
              attempt_id TEXT, unit_id TEXT, q_number TEXT, user_answer TEXT, right_answer TEXT,
              correct INTEGER, type_key TEXT, type_name TEXT, channel TEXT, at REAL,
              PRIMARY KEY(attempt_id, q_number))""",
            """CREATE TABLE IF NOT EXISTS cards(
              key TEXT PRIMARY KEY, unit_id TEXT, q_number TEXT, channel TEXT, type_key TEXT, type_name TEXT,
              title TEXT, due REAL, interval REAL, ease REAL, reps INTEGER, lapses INTEGER,
              last_answer TEXT, mastered INTEGER DEFAULT 0, created_at REAL)""",
            "CREATE TABLE IF NOT EXISTS review_log(id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT, at REAL, correct INTEGER, answer TEXT)",
            "CREATE TABLE IF NOT EXISTS drafts(unit_id TEXT PRIMARY KEY, text TEXT, words INTEGER, seconds INTEGER, updated_at REAL, done INTEGER DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS disputes(unit_id TEXT, q_number TEXT, at REAL, note TEXT)",
            "CREATE INDEX IF NOT EXISTS responses_unit ON responses(unit_id)",
            "CREATE INDEX IF NOT EXISTS cards_due ON cards(due)",
            """CREATE TABLE IF NOT EXISTS mocks(
              id TEXT PRIMARY KEY, kind TEXT, unit_ids TEXT, started_at REAL, finished_at REAL,
              correct INTEGER, total INTEGER, band REAL)""",
            "CREATE TABLE IF NOT EXISTS causes(unit_id TEXT, q_number TEXT, cause TEXT, channel TEXT, at REAL, PRIMARY KEY(unit_id, q_number))",
            "CREATE TABLE IF NOT EXISTS dictation(unit_id TEXT, sentence_index INTEGER, score REAL, at REAL, PRIMARY KEY(unit_id, sentence_index))",
            "CREATE TABLE IF NOT EXISTS dictation_history(unit_id TEXT, sentence_index INTEGER, at REAL, PRIMARY KEY(unit_id,sentence_index,at))",
            """CREATE TABLE IF NOT EXISTS spell_cards(
              key TEXT PRIMARY KEY, unit_id TEXT, q_number TEXT, word TEXT, due REAL, interval REAL,
              reps INTEGER DEFAULT 0, lapses INTEGER DEFAULT 0, created_at REAL)""",
            "CREATE TABLE IF NOT EXISTS spell_log(id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT, at REAL, correct INTEGER, answer TEXT)",
            """CREATE TABLE IF NOT EXISTS vocab(
              key TEXT PRIMARY KEY, word TEXT, phonetic TEXT, brief TEXT, definition TEXT, note TEXT DEFAULT '',
              due REAL, interval REAL DEFAULT 0, reps INTEGER DEFAULT 0, lapses INTEGER DEFAULT 0,
              mastered INTEGER DEFAULT 0, created_at REAL, updated_at REAL)""",
            "CREATE INDEX IF NOT EXISTS vocab_due ON vocab(due)",
            """CREATE TABLE IF NOT EXISTS vocab_sources(
              id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT, form TEXT, unit_id TEXT DEFAULT '', channel TEXT DEFAULT '',
              title TEXT DEFAULT '', part TEXT DEFAULT '', q_number TEXT DEFAULT '', sentence_index INTEGER DEFAULT -1,
              sentence TEXT DEFAULT '', kind TEXT, audio_start REAL, audio_end REAL, at REAL,
              UNIQUE(key, unit_id, sentence_index, q_number, kind))""",
            "CREATE INDEX IF NOT EXISTS vocab_sources_key ON vocab_sources(key)",
            "CREATE TABLE IF NOT EXISTS claude_chats(id INTEGER PRIMARY KEY AUTOINCREMENT, unit_id TEXT, session_id TEXT, role TEXT, text TEXT, at REAL)",
            "CREATE INDEX IF NOT EXISTS claude_chats_unit ON claude_chats(unit_id)",
            "CREATE TABLE IF NOT EXISTS vocab_log(id INTEGER PRIMARY KEY AUTOINCREMENT, key TEXT, at REAL, mode TEXT, grade INTEGER, answer TEXT)",
            """CREATE TABLE IF NOT EXISTS writing_reviews(
              id INTEGER PRIMARY KEY AUTOINCREMENT, unit_id TEXT, task INTEGER, essay TEXT, words INTEGER, model TEXT,
              c1 REAL, cc REAL, lr REAL, gra REAL, overall REAL, report TEXT, at REAL)""",
            "CREATE INDEX IF NOT EXISTS writing_reviews_unit ON writing_reviews(unit_id)",
            "CREATE TABLE IF NOT EXISTS question_notes(unit_id TEXT, q_number TEXT, text TEXT, updated_at REAL, PRIMARY KEY(unit_id, q_number))",
            """CREATE TABLE IF NOT EXISTS speaking_sessions(
              id INTEGER PRIMARY KEY AUTOINCREMENT, mode TEXT, started_at REAL, duration REAL, transcript TEXT,
              audio TEXT, live_model TEXT, grader_model TEXT, fc REAL, lr REAL, gra REAL, p REAL, overall REAL,
              report TEXT, error TEXT)""",
            "CREATE TABLE IF NOT EXISTS speaking_banks(name TEXT PRIMARY KEY, season TEXT, source TEXT, imported_at REAL)",
            """CREATE TABLE IF NOT EXISTS speaking_topics(
              id INTEGER PRIMARY KEY AUTOINCREMENT, bank TEXT, part INTEGER, title TEXT, questions TEXT,
              ending TEXT DEFAULT '', followups TEXT DEFAULT '[]', is_new INTEGER DEFAULT 0, sort INTEGER)""",
            "CREATE INDEX IF NOT EXISTS speaking_topics_bank ON speaking_topics(bank)",
        )
    }
}
