package com.vh.lexi.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FsrsVectorsTest {
    @Test
    fun `every scheduling scenario matches ts-fsrs answer by answer`() {
        val scenarios = JSONArray(vectors("fsrs.json")).objects()
        assertTrue(scenarios.size >= 8)
        for (s in scenarios) {
            val w = s.optJSONArray("w")?.let { a -> DoubleArray(a.length()) { a.getDouble(it) } } ?: Fsrs.DEFAULT_W
            val fsrs = Fsrs(retention = s.getDouble("retention"), w = w)
            val start = s.getLong("start")
            var card = Card(id = "n1.recognize", noteId = "n1", deckId = "d1", template = "recognize", due = start, createdAt = start, updatedAt = start)
            s.optJSONObject("startMemory")?.let { card = card.copy(stability = it.getDouble("stability"), difficulty = it.getDouble("difficulty")) }
            for ((i, step) in s.getJSONArray("steps").objects().withIndex()) {
                card = fsrs.next(card, step.getLong("at"), step.getInt("rating"))
                val e = step.getJSONObject("expect")
                val where = "${s.getString("name")} step $i"
                assertEquals(e.getInt("state"), card.state, "$where state")
                assertEquals(e.getLong("due"), card.due, "$where due")
                assertEquals(e.getDouble("stability"), card.stability, 1e-7, "$where stability")
                assertEquals(e.getDouble("difficulty"), card.difficulty, 1e-7, "$where difficulty")
                assertEquals(e.getDouble("scheduledDays"), card.scheduledDays, 0.0, "$where scheduledDays")
                assertEquals(e.getInt("learningSteps"), card.learningSteps, "$where learningSteps")
                assertEquals(e.getInt("reps"), card.reps, "$where reps")
                assertEquals(e.getInt("lapses"), card.lapses, "$where lapses")
                assertEquals(e.getLong("lastReview"), card.lastReview, "$where lastReview")
            }
        }
    }

    @Test
    fun `interval labels`() {
        assertEquals("<1p", Fsrs.formatInterval(30_000))
        assertEquals("10p", Fsrs.formatInterval(10 * 60_000L))
        assertEquals("3g", Fsrs.formatInterval(3 * 3_600_000L))
        assertEquals("3ng", Fsrs.formatInterval(3 * 86_400_000L))
        assertEquals("3th", Fsrs.formatInterval(90 * 86_400_000L))
    }
}

class TemplateVectorsTest {
    @Test
    fun `templates render the same blocks as the web app`() {
        val root = JSONObject(vectors("templates.json"))
        val layouts = root.getJSONArray("layouts").objects().map(::layoutFromJson)
        for ((n, c) in root.getJSONArray("cases").objects().withIndex()) {
            val note = noteFromJson(c.getJSONObject("note"))
            val layout = layouts[c.getInt("layoutIndex")]
            val per = c.getJSONObject("templates")
            for (id in listOf("recognize", "recall", "cloze", "listen")) {
                val e = per.getJSONObject(id)
                val t = template("vocab", id)!!
                val where = "case $n template $id"
                assertEquals(e.getBoolean("applies"), t.applies(note), "$where applies")
                if (!e.getBoolean("applies")) continue
                assertEquals(e.getString("mode"), t.mode.name.lowercase(), "$where mode")
                assertEquals(JSONArray(e.getJSONArray("front").objects().map { it.canon() }).toString(), JSONArray(t.front(note, layout).map { it.toJson().canon() }).toString(), "$where front")
                assertEquals(JSONArray(e.getJSONArray("back").objects().map { it.canon() }).toString(), JSONArray(t.back(note, layout).map { it.toJson().canon() }).toString(), "$where back")
                if (!e.isNull("expected")) assertEquals(e.getJSONArray("expected").strings(), t.expected(note), "$where expected")
                assertEquals(if (e.isNull("speakFront")) null else e.getString("speakFront"), t.speakFront(note), "$where speakFront")
                assertEquals(if (e.isNull("speakBack")) null else e.getString("speakBack"), t.speakBack(note), "$where speakBack")
            }
            val all = mapOf("vocab" to listOf("recognize", "recall", "cloze", "listen"))
            assertEquals(c.getJSONArray("wanted").strings(), wantedTemplates(note, all), "case $n wanted")
            assertEquals(c.getJSONArray("wantedDefault").strings(), wantedTemplates(note, Prefs().templates), "case $n wantedDefault")
        }
    }

    @Test
    fun `the fill-in-the-blank card asks one phrase per review like the web app`() {
        val root = JSONObject(vectors("templates.json"))
        val layout = layoutFromJson(root.getJSONArray("layouts").getJSONObject(0))
        val t = template("vocab", "cloze")!!
        val cases = root.getJSONArray("study").objects()
        assertTrue(cases.any { it.getJSONArray("phrases").length() > 0 }, "the vectors cover notes with phrases")
        for ((n, c) in cases.withIndex()) {
            val note = noteFromJson(c.getJSONObject("note"))
            val where = "study case $n (${note.fields["word"].str()}, reps ${c.getInt("reps")})"
            val phrases = c.getJSONArray("phrases").objects().map { it.getString("text") to it.getString("vi") }
            assertEquals(phrases, phrasesOf(note).map { it.text to it.vi }, "$where phrases")
            val v = studyNote(note, "cloze", c.getInt("reps"))
            assertEquals(c.getJSONArray("examples").strings(), v.fields["examples"].items(), "$where examples")
            assertEquals(c.getJSONArray("examplesVi").strings(), v.fields["examplesVi"].items(), "$where examplesVi")
            assertEquals(c.getBoolean("applies"), t.applies(v), "$where applies")
            if (!c.getBoolean("applies")) continue
            assertEquals(JSONArray(c.getJSONArray("front").objects().map { it.canon() }).toString(), JSONArray(t.front(v, layout).map { it.toJson().canon() }).toString(), "$where front")
            assertEquals(JSONArray(c.getJSONArray("back").objects().map { it.canon() }).toString(), JSONArray(t.back(v, layout).map { it.toJson().canon() }).toString(), "$where back")
            assertEquals(c.getJSONArray("expected").strings(), t.expected(v), "$where expected")
            assertEquals(if (c.isNull("speakBack")) null else c.getString("speakBack"), t.speakBack(v), "$where speakBack")
        }
    }

    @Test
    fun `recognize and recall cards show one phrase per review like the web app`() {
        val root = JSONObject(vectors("templates.json"))
        val layout = layoutFromJson(root.getJSONArray("layouts").getJSONObject(0))
        val notes = root.getJSONArray("turnNotes").objects().map { noteFromJson(it) }
        val cases = root.getJSONArray("turns").objects()
        assertTrue(cases.size >= 10, "the vectors cover recognize and recall turns")
        for ((n, c) in cases.withIndex()) {
            val note = notes[c.getInt("noteIndex")]
            val tid = c.getString("templateId")
            val where = "turn case $n (${note.fields["word"].str()}, $tid, reps ${c.getInt("reps")})"
            val v = studyNote(note, tid, c.getInt("reps"))
            val t = template("vocab", tid)!!
            assertEquals(c.getJSONArray("phrases").strings(), v.fields["phrases"].items(), "$where phrases")
            assertEquals(JSONArray(c.getJSONArray("front").objects().map { it.canon() }).toString(), JSONArray(t.front(v, layout).map { it.toJson().canon() }).toString(), "$where front")
            assertEquals(JSONArray(c.getJSONArray("back").objects().map { it.canon() }).toString(), JSONArray(t.back(v, layout).map { it.toJson().canon() }).toString(), "$where back")
        }
    }

    @Test
    fun `grammar fill cards and result notes match the web app`() {
        val root = JSONObject(vectors("templates.json"))
        val layout = layoutFromJson(root.getJSONArray("layouts").getJSONObject(0))
        val t = template("grammar", "fill")!!
        for ((n, c) in root.getJSONArray("grammar").objects().withIndex()) {
            val note = noteFromJson(c.getJSONObject("note"))
            val where = "grammar case $n"
            assertEquals(c.getBoolean("applies"), t.applies(note), "$where applies")
            if (c.getBoolean("applies")) {
                assertEquals(c.getString("mode"), t.mode.name.lowercase(), "$where mode")
                assertEquals(JSONArray(c.getJSONArray("front").objects().map { it.canon() }).toString(), JSONArray(t.front(note, layout).map { it.toJson().canon() }).toString(), "$where front")
                assertEquals(JSONArray(c.getJSONArray("back").objects().map { it.canon() }).toString(), JSONArray(t.back(note, layout).map { it.toJson().canon() }).toString(), "$where back")
                assertEquals(c.getJSONArray("expected").strings(), t.expected(note), "$where expected")
                assertEquals(if (c.isNull("speakBack")) null else c.getString("speakBack"), t.speakBack(note), "$where speakBack")
            }
            assertEquals(c.getJSONArray("wanted").strings(), wantedTemplates(note, null), "$where wanted")
            val exact = findExact(note.fields["sentence"].str(), note.fields["answer"].str())
            if (c.isNull("exact")) assertNull(exact, where) else assertEquals(c.getJSONArray("exact").let { it.getInt(0) to it.getInt(1) }, exact, "$where exact")
        }
        // A test result holds scores, not cards; it is not material for the library.
        val no = root.getJSONObject("noCards")
        val result = Note(id = "t1", type = no.getString("type"), deckId = "d1", fields = mapOf("name" to FieldValue.Text("Test 1")), createdAt = 0, updatedAt = 0)
        assertEquals(no.getJSONArray("wanted").strings(), wantedTemplates(result, null))
        assertEquals(false, isMaterial(result))
        assertEquals(true, isMaterial(result.copy(type = "grammar")))
    }

    @Test
    fun `cloze and typed-answer checks match`() {
        val root = JSONObject(vectors("templates.json"))
        for (c in root.getJSONArray("clozes").objects()) {
            val r = clozeSentence(c.getString("sentence"), c.getString("word"))
            if (c.isNull("result")) assertNull(r, c.toString())
            else {
                assertEquals(c.getJSONObject("result").getString("text"), r?.text, c.toString())
                assertEquals(c.getJSONObject("result").getString("answer"), r?.answer, c.toString())
            }
            val at = findWord(c.getString("sentence"), c.getString("word"))
            if (c.isNull("at")) assertNull(at, c.toString())
            else assertEquals(c.getJSONArray("at").let { it.getInt(0) to it.getInt(1) }, at, c.toString())
        }
        for (c in root.getJSONArray("typed").objects()) {
            val exp = c.getJSONArray("expected").strings()
            assertEquals(c.getString("normalized"), normalizeAnswer(c.getString("typed")), c.toString())
            assertEquals(c.getString("verdict").uppercase(), checkTyped(c.getString("typed"), exp).name, c.toString())
        }
    }
}

class MorphyVectorsTest {
    @Test
    fun `base forms match`() {
        for (c in JSONArray(vectors("morphy.json")).objects()) {
            assertEquals(c.getJSONArray("forms").strings(), baseForms(c.getString("word")), c.getString("word"))
        }
    }
}

class QueueVectorsTest {
    @Test
    fun `queues and session order match the web app`() {
        for (s in JSONArray(vectors("queue.json")).objects()) {
            val inp = s.getJSONObject("input")
            val p = inp.getJSONObject("prefs")
            val prefs = Prefs(newPerDay = p.getInt("newPerDay"), maxReviewsPerDay = p.getInt("maxReviewsPerDay"), dayStartHour = p.getInt("dayStartHour"))
            val cards = s.getJSONArray("cards").objects().map(::cardFromJson)
            val today = if (inp.isNull("today")) null else inp.getJSONObject("today").let { t ->
                Daily(id = "x", newCards = t.getLong("newCards"), newByDeck = t.optJSONObject("newByDeck")?.let { m -> m.keys().asSequence().associateWith { k -> m.getLong(k) } } ?: emptyMap())
            }
            val now = inp.getLong("now")
            val q = buildQueue(
                QueueInput(
                    cards = cards, eligible = { it.id != "ineligible" }, today = today, prefs = prefs, now = now,
                    deckId = if (inp.isNull("deckId")) null else inp.getString("deckId"), buried = inp.getJSONArray("buried").strings().toSet(),
                    learnAheadMs = inp.getLong("learnAheadMs"), zone = ZoneOffset.UTC,
                    meanings = inp.optJSONObject("meanings")?.let { m -> m.keys().asSequence().associateWith { k -> m.getJSONArray(k).strings() } },
                    deckWeights = inp.optJSONObject("deckWeights")?.let { m -> m.keys().asSequence().associateWith { k -> m.getInt(k) } },
                    noteIds = inp.optJSONArray("noteIds")?.strings()?.toSet(),
                    reviewAheadDays = inp.optInt("reviewAheadDays", 0),
                ),
            )
            val name = s.getString("name")
            assertEquals(s.getJSONArray("learning").strings(), q.learning.map { it.id }, "$name learning")
            assertEquals(s.getJSONArray("review").strings(), q.review.map { it.id }, "$name review")
            assertEquals(s.getJSONArray("newCards").strings(), q.newCards.map { it.id }, "$name new")
            assertEquals(s.getJSONArray("freeNew").strings(), q.freeNew.map { it.id }, "$name free")
            val c = s.getJSONObject("counts")
            assertEquals(Counts(c.getInt("new"), c.getInt("learning"), c.getInt("review")), q.counts, "$name counts")

            val order = ArrayList<String>()
            var sess = SessionState()
            var rest = q
            repeat(20) {
                val next = pickNext(rest, sess, now) ?: return@repeat
                if (order.size > it) return@repeat
                order += next.id
                sess = SessionState(sess.shown + 1, sess.shownNew + if (next.state == CardState.NEW) 1 else 0)
                rest = Queue(rest.learning.filter { x -> x.id != next.id }, rest.review.filter { x -> x.id != next.id }, rest.newCards.filter { x -> x.id != next.id }, rest.counts)
            }
            assertEquals(s.getJSONArray("order").strings(), order, "$name order")
        }
    }
}

class ConfusablesVectorsTest {
    private val root = JSONObject(vectors("confusables.json"))
    private val notes = root.getJSONArray("notes").objects().map(::noteFromJson)

    @Test
    fun `meaning phrases match`() {
        for (c in root.getJSONArray("phrases").objects()) assertEquals(c.getJSONArray("phrases").strings(), meaningPhrases(c.getString("vi")), c.toString())
    }

    @Test
    fun `confusable lists match the web app`() {
        for (l in root.getJSONArray("lists").objects()) {
            val note = notes.first { it.id == l.getString("noteId") }
            val expected = l.getJSONArray("confusables").objects().map {
                Confusable(it.getString("noteId"), it.getString("word"), it.getString("pos"), it.getString("vi"), it.getString("en"), it.getString("reason"))
            }
            assertEquals(expected, confusables(note, notes), "note ${note.id}")
        }
    }

    @Test
    fun `typed confusables, hints and ratings match`() {
        val conv = confusables(notes[0], notes)
        for (t in root.getJSONArray("typed").objects()) {
            assertEquals(if (t.isNull("match")) null else t.getString("match"), matchConfusable(t.getString("typed"), conv)?.noteId, t.toString())
        }
        for (h in root.getJSONArray("hints").objects()) {
            assertEquals(h.getString("hint"), answerHint(h.getString("answer"), h.getInt("shown")), h.toString())
            assertEquals(h.getInt("letters"), letterCount(h.getString("answer")), h.toString())
        }
        for (t in root.getJSONArray("targets").objects()) {
            val target = typingTarget(t.getJSONArray("expected").strings())
            assertEquals(t.getString("word"), target.word, t.toString())
            assertEquals(if (t.isNull("ending")) null else t.getString("ending"), target.ending, t.toString())
            assertEquals(t.getString("note"), hintNote(target), t.toString())
            assertEquals(t.getInt("letters"), letterCount(target.word), t.toString())
            assertEquals(t.getString("hint"), answerHint(target.word, 1), t.toString())
        }
        for (r in root.getJSONArray("ratings").objects()) {
            val v = Verdict.valueOf(r.getString("verdict").uppercase())
            assertEquals(r.getInt("rating"), suggestedRatingWith(v, r.getInt("extraHints"), r.getBoolean("retried")), r.toString())
        }
    }
}
