package com.vh.lexi.core

import java.text.Normalizer

/**
 * Note-type registry (port of shared/notetypes.ts): the extension point for TOEIC / IELTS material.
 * Add a NoteTypeDef to [NOTE_TYPES]; storage, sync, scheduling, queues and the library already work on any type.
 * shared/vectors/templates.json pins the output of every template.
 */
sealed interface Block {
    data class Title(val text: String) : Block
    data class Ipa(val text: String) : Block
    data class Speak(val text: String) : Block
    data class Badge(val text: String) : Block
    data class Text(val text: String, val tone: String? = null) : Block // tone: strong | muted
    data class Quote(val text: String) : Block
    /**
     * An example sentence; [at] = start until end (exclusive) of the studied word in it, [vi] = its translation.
     * [phrase] marks a short phrase (3-5 words, one per meaning) rather than a full sentence; it stays out of [rotateExamples].
     * [wrong] lists the trap options of a grammar sentence, shown struck through (library view only).
     */
    data class Example(val text: String, val at: Pair<Int, Int>? = null, val vi: String? = null, val phrase: Boolean = false, val wrong: List<String> = emptyList()) : Block
    /** The learner's memory tip (sound-alike pun or short hook), shown in its own box. */
    data class Memo(val text: String) : Block
    /** Secondary text, collapsed under [label] until the learner opens it. */
    data class Fold(val label: String, val text: String) : Block
    /** A large play button that reads [text] aloud (listening cards). */
    data class Listen(val text: String) : Block
    /** A small section heading (the library's view of a whole note). */
    data class Label(val text: String) : Block
}

/** "flip" = think, reveal, self-rate; "type" = type the answer, then self-rate. */
enum class AnswerMode { FLIP, TYPE }

interface TemplateDef {
    val id: String
    val label: String
    val description: String
    val mode: AnswerMode
    fun applies(note: Note): Boolean
    fun front(note: Note, layout: CardLayout): List<Block>
    fun back(note: Note, layout: CardLayout): List<Block>
    fun expected(note: Note): List<String> = emptyList()
    fun speakFront(note: Note): String? = null
    fun speakBack(note: Note): String? = null
}

data class FieldDef(val key: String, val label: String, val kind: String, val required: Boolean = false, val maxLength: Int, val placeholder: String? = null)

interface NoteTypeDef {
    val id: String
    val label: String
    val fields: List<FieldDef>
    val templates: List<TemplateDef>
    fun title(note: Note): String
    fun subtitle(note: Note): String
    fun searchText(note: Note): String
}

// ------------------------------------------------------------------ helpers

private val ESCAPE_RE = Regex("[.*+?^\${}()|\\[\\]\\\\]")
private fun escapeRe(s: String) = ESCAPE_RE.replace(s) { "\\" + it.value }

data class Cloze(val text: String, val answer: String)

/** Blanks out [word] (allowing common inflections of its first word) in [sentence]; null when absent. */
fun clozeSentence(sentence: String, word: String): Cloze? {
    val (start, end) = findWord(sentence, word) ?: return null
    return Cloze(sentence.substring(0, start) + "_____" + sentence.substring(end), sentence.substring(start, end))
}

/** Where [word] (or an inflection of its first word) occurs in [sentence]: start until end (exclusive), or null. */
fun findWord(sentence: String, word: String): Pair<Int, Int>? {
    val re = wordRegex(word) ?: return null
    val m = re.find(sentence) ?: return null
    return m.range.first to m.range.last + 1
}

/**
 * Compiled patterns of [findWord], by word. Java compiles a Regex on every construction (JavaScript engines cache
 * them), and the study queue asks every cloze card whether its example contains the word: ~600 compilations per queue
 * build, several builds per rating, on the main thread.
 */
private val wordRegexes = object : LinkedHashMap<String, Regex?>(256, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Regex?>?) = size > 4096
}

private fun wordRegex(word: String): Regex? = synchronized(wordRegexes) {
    if (wordRegexes.containsKey(word)) wordRegexes[word] else buildWordRegex(word).also { wordRegexes[word] = it }
}

private fun buildWordRegex(word: String): Regex? {
    val parts = word.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (parts.isEmpty()) return null
    val h = parts[0].lowercase()
    val rest = parts.drop(1)
    val stemLen = if (h.length >= 6) h.length - 2 else if (h.length >= 4) h.length - 1 else h.length
    val stem = h.substring(0, stemLen)
    val last = escapeRe(h.last().toString())
    // Letters are any Unicode letter, so "cafés" is one word and never cut to "caf" + "és"; (?iu) = the TS "iu" flags.
    val headRe = if (h.length >= 4) "${escapeRe(stem)}\\p{L}*" else "${escapeRe(h)}$last?(?:s|es|ed|d|ing)?"
    return Regex("(?iu)(?<!\\p{L})(${(listOf(headRe) + rest.map { escapeRe(it) }).joinToString("\\s+")})(?!\\p{L})")
}

fun normalizeAnswer(s: String): String =
    Normalizer.normalize(s.lowercase(), Normalizer.Form.NFKD)
        .replace(Regex("[\\u0300-\\u036f]"), "")
        .replace(Regex("[^a-z0-9' ]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

private fun levenshtein(a: String, b: String): Int {
    var prev = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val cur = IntArray(b.length + 1)
        cur[0] = i
        for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        prev = cur
    }
    return prev[b.length]
}

enum class Verdict { CORRECT, CLOSE, WRONG }

fun checkTyped(typed: String, expected: List<String>): Verdict {
    val t = normalizeAnswer(typed)
    if (t.isEmpty()) return Verdict.WRONG
    var best = Int.MAX_VALUE
    for (e in expected) {
        val n = normalizeAnswer(e)
        if (n == t) return Verdict.CORRECT
        best = minOf(best, levenshtein(t, n))
    }
    return if (best == 1 && t.length >= 5) Verdict.CLOSE else Verdict.WRONG
}

/** Suggested rating for a typed verdict (the learner can still choose another). */
fun suggestedRating(v: Verdict): Int = when (v) { Verdict.CORRECT -> 3; Verdict.CLOSE -> 2; Verdict.WRONG -> 1 }

// ------------------------------------------------------------------ short phrases (one per meaning)

/** One short phrase of a word: "accommodate 200 guests" and what it means in that setting. */
data class Phrase(val text: String, val vi: String)

/** Longest phrase line kept (`text | vi`), also the field's per-line limit. */
const val PHRASE_LINE_MAX = 120

private val SPACES = Regex("\\s+")

/** "accommodate 200 guests | chứa được 200 khách" -> Phrase. The translation is optional. */
fun parsePhrase(line: String): Phrase? {
    val bar = line.indexOf('|')
    val text = (if (bar < 0) line else line.substring(0, bar)).replace(SPACES, " ").trim()
    val vi = if (bar < 0) "" else line.substring(bar + 1).replace(SPACES, " ").trim()
    return if (text.isEmpty()) null else Phrase(text, vi)
}

/** The phrases of a vocab note that contain the word (a phrase without it could not be blanked out). */
fun phrasesOf(note: Note): List<Phrase> {
    val word = note.fields["word"].str()
    if (word.isEmpty()) return emptyList()
    return note.fields["phrases"].items().mapNotNull(::parsePhrase).filter { findWord(it.text, word) != null }
}

/** The phrases as answer-side blocks: the word highlighted, its meaning underneath. */
fun phraseBlocks(note: Note): List<Block> {
    val word = note.fields["word"].str()
    return phrasesOf(note).map { Block.Example(it.text, findWord(it.text, word), it.vi.ifEmpty { null }, phrase = true) }
}

/**
 * The note as one card shows it (port of shared/notetypes.ts `studyNote`). A fill-in-the-blank card asks a different
 * meaning each review: the phrase at [reps] mod (number of phrases) goes in front of the examples, so every part of the
 * template (blank, hint, accepted forms, read-aloud) follows it. Recognize and recall cards turn `phrases` the same
 * way ([rotatePhrases]). Other templates, and notes without phrases, are shown as they are.
 */
fun studyNote(note: Note, templateId: String, reps: Int): Note {
    if (note.type == "pattern") return studyPattern(note, templateId, reps)
    if (note.type == "vocab" && (templateId == "recognize" || templateId == "recall")) return rotatePhrases(note, reps)
    if (note.type != "vocab" || templateId != "cloze") return note
    val ps = phrasesOf(note)
    if (ps.isEmpty()) return note
    val p = ps[((reps % ps.size) + ps.size) % ps.size]
    // Translations stay aligned with their sentences: without one for the phrase, the old ones would slide onto it.
    val examplesVi = if (p.vi.isNotEmpty()) listOf(p.vi) + note.fields["examplesVi"].items() else emptyList()
    return note.copy(fields = note.fields + mapOf("examples" to FieldValue.Items(listOf(p.text) + note.fields["examples"].items()), "examplesVi" to FieldValue.Items(examplesVi)))
}

/**
 * The recognize and recall cards show one phrase as the setting of the word ([contextPhrase]) and take a different one
 * each review: the usable phrase at [reps] mod (their number) moves to the front of `phrases`, the others keep their
 * order. Lines that cannot be used stay after it, so the field keeps every line.
 */
private fun rotatePhrases(note: Note, reps: Int): Note {
    val word = note.fields["word"].str()
    val lines = note.fields["phrases"].items()
    val usable = lines.filter { l -> parsePhrase(l)?.let { findWord(it.text, word) != null } == true }
    if (usable.size < 2) return note
    val pick = usable[((reps % usable.size) + usable.size) % usable.size]
    val i = lines.indexOf(pick)
    if (i <= 0) return note
    return note.copy(fields = note.fields + ("phrases" to FieldValue.Items(listOf(pick) + lines.subList(0, i) + lines.subList(i + 1, lines.size))))
}

/**
 * The phrase a recognize or recall card puts on its front: the first usable one ([studyNote] rotates them each review),
 * when the layout shows examples. null = the card looks as it did before phrases existed.
 */
fun contextPhrase(note: Note, l: CardLayout): Phrase? =
    if (note.type != "vocab" || !l.showExamples) null else phrasesOf(note).firstOrNull()

/** Prefix of the whole meaning line when a phrase's own meaning is shown first. */
const val GENERAL_MEANING = "Nghĩa chung: "

// ------------------------------------------------------------------ vocab

private fun Note.f(key: String) = fields[key]

/** The first example that contains the word: its index (to find its translation), the sentence and the blanked version. */
private data class Found(val index: Int, val sentence: String, val cloze: Cloze)

private fun firstExampleWith(n: Note): Found? {
    val word = n.f("word").str()
    for ((i, ex) in n.f("examples").items().withIndex()) clozeSentence(ex, word)?.let { return Found(i, ex, it) }
    return null
}

private fun meaningLine(n: Note) = n.f("vi").str().ifEmpty { n.f("en").str() }

/** Translation of example [i]; translations are kept in the same order as the examples. */
private fun exampleVi(n: Note, i: Int) = n.f("examplesVi").items().getOrNull(i) ?: ""

private fun exampleBlock(n: Note, sentence: String, i: Int) =
    Block.Example(sentence, findWord(sentence, n.f("word").str()), exampleVi(n, i).ifEmpty { null })

private const val EN_LABEL = "Định nghĩa Anh-Anh"

/**
 * The answer side, in the order that makes a word click fastest for a Vietnamese learner: the Vietnamese meaning,
 * then examples (word highlighted, with their translation), the memory tip, and the English definition folded away.
 */
private fun detailBlocks(
    n: Note,
    l: CardLayout,
    skipExamples: Boolean = false,
    skipVi: Boolean = false,
    skipEn: Boolean = false,
    skipFirstPhrase: Boolean = false,
    generalVi: Boolean = false,
): List<Block> = buildList {
    val vi = if (skipVi) "" else n.f("vi").str()
    val en = if (skipEn) "" else n.f("en").str()
    // After a phrase's own meaning, the whole meaning line is the general one: plain, labelled, under it.
    if (l.showVi && vi.isNotEmpty()) add(if (generalVi) Block.Text(GENERAL_MEANING + vi) else Block.Text(vi, "strong"))
    // The short phrases, one per meaning, sit next to the meanings: they are what ties each meaning to a use.
    if (l.showExamples) addAll(phraseBlocks(n).drop(if (skipFirstPhrase) 1 else 0))
    if (l.showExamples && !skipExamples) n.f("examples").items().forEachIndexed { i, e -> add(exampleBlock(n, e, i)) }
    if (l.showMnemonic && n.f("mnemonic").str().isNotEmpty()) add(Block.Memo(n.f("mnemonic").str()))
    if (l.showEn && en.isNotEmpty()) add(if ((l.showVi && vi.isNotEmpty()) || skipVi) Block.Fold(EN_LABEL, en) else Block.Text(en, "strong"))
}

private fun wordHeader(n: Note, l: CardLayout, skipPos: Boolean = false): List<Block> = buildList {
    add(Block.Title(n.f("word").str()))
    if (l.showPos && !skipPos && n.f("pos").str().isNotEmpty()) add(Block.Badge(n.f("pos").str()))
    if (l.showIpa && n.f("ipa").str().isNotEmpty()) add(Block.Ipa(n.f("ipa").str()))
    add(Block.Speak(n.f("word").str()))
}

private object Recognize : TemplateDef {
    override val id = "recognize"
    override val label = "Nhận biết (Anh → nghĩa)"
    override val description = "Thấy từ tiếng Anh, nhớ nghĩa."
    override val mode = AnswerMode.FLIP
    override fun applies(note: Note) = note.f("word").str().isNotEmpty() && meaningLine(note).isNotEmpty()
    // One short phrase under the word gives it a setting without giving its meaning away (no translation on the front).
    override fun front(note: Note, layout: CardLayout) = buildList<Block> {
        add(Block.Title(note.f("word").str()))
        if (layout.showIpa && note.f("ipa").str().isNotEmpty()) add(Block.Ipa(note.f("ipa").str()))
        add(Block.Speak(note.f("word").str()))
        contextPhrase(note, layout)?.let { add(Block.Example(it.text, findWord(it.text, note.f("word").str()), null, phrase = true)) }
    }
    // The front (with its phrase) stays above the back: the back opens with what the word means in that phrase, then
    // the general meaning and the other phrases.
    override fun back(note: Note, layout: CardLayout) = buildList<Block> {
        val p = contextPhrase(note, layout)
        val own = if (p != null && layout.showVi) p.vi else ""
        if (layout.showPos && note.f("pos").str().isNotEmpty()) add(Block.Badge(note.f("pos").str()))
        if (own.isNotEmpty()) add(Block.Text(own, "strong"))
        addAll(detailBlocks(note, layout, skipFirstPhrase = p != null, generalVi = own.isNotEmpty()))
    }
    override fun speakFront(note: Note) = note.f("word").str()
}

private object Recall : TemplateDef {
    override val id = "recall"
    override val label = "Nhớ lại (nghĩa → gõ từ)"
    override val description = "Thấy nghĩa, tự gõ lại từ tiếng Anh. Nhớ chủ động nên bền hơn."
    override val mode = AnswerMode.TYPE
    override fun applies(note: Note) = note.f("word").str().isNotEmpty() && meaningLine(note).isNotEmpty()
    override fun front(note: Note, layout: CardLayout) = buildList<Block> {
        if (layout.showPos && note.f("pos").str().isNotEmpty()) add(Block.Badge(note.f("pos").str()))
        val vi = note.f("vi").str()
        val en = note.f("en").str()
        // A phrase's own meaning points at one word far better than the whole meaning line, which synonyms share: it is
        // the question, the whole line goes under it. The English phrase itself stays hidden, so the word is still recalled.
        val own = contextPhrase(note, layout)?.vi ?: ""
        if (own.isNotEmpty()) {
            add(Block.Text(own, "strong"))
            if (vi.isNotEmpty()) add(Block.Text(GENERAL_MEANING + vi, "muted"))
        } else if (vi.isNotEmpty()) add(Block.Text(vi, "strong"))
        else if (en.isNotEmpty()) add(Block.Text(en, "strong"))
        if (vi.isNotEmpty() && en.isNotEmpty() && layout.showEn) add(Block.Fold(EN_LABEL, en))
    }
    // The front stays on screen above the back once revealed; its badge is not repeated.
    override fun back(note: Note, layout: CardLayout) = buildList<Block> {
        addAll(wordHeader(note, layout, skipPos = true))
        if (layout.showExamples) {
            addAll(phraseBlocks(note))
            note.f("examples").items().forEachIndexed { i, e -> add(exampleBlock(note, e, i)) }
        }
    }
    override fun expected(note: Note) = listOf(note.f("word").str())
    override fun speakBack(note: Note) = note.f("word").str()
}

/**
 * Typed answers for cards that blank the word out of an example: the word being learned first (the answer hint
 * spells it out), then the form the sentence uses when it differs ("sail", "sailed"). Both are correct.
 */
private fun clozeExpected(note: Note): List<String> {
    val word = note.f("word").str()
    val form = firstExampleWith(note)?.cloze?.answer ?: ""
    return if (form.isNotEmpty() && normalizeAnswer(form) != normalizeAnswer(word)) listOf(word, form) else listOf(word)
}

private object ClozeTemplate : TemplateDef {
    override val id = "cloze"
    override val label = "Điền vào chỗ trống"
    override val description = "Cụm hoặc câu ví dụ che mất từ, mỗi lần hỏi một nghĩa; gợi ý bằng bản dịch (nếu có) hoặc nghĩa của từ."
    override val mode = AnswerMode.TYPE
    override fun applies(note: Note) = note.f("word").str().isNotEmpty() && (firstExampleWith(note) != null || phrasesOf(note).isNotEmpty())
    override fun front(note: Note, layout: CardLayout) = buildList<Block> {
        val c = firstExampleWith(note)
        c?.let { add(Block.Quote(it.cloze.text)) }
        // The sentence's own translation points at exactly one word, which a bare meaning shared with synonyms does not.
        val tr = c?.let { exampleVi(note, it.index) } ?: ""
        if (tr.isNotEmpty()) add(Block.Text(tr))
        else {
            val hint = note.f("vi").str().ifEmpty { note.f("en").str() }
            if (hint.isNotEmpty()) add(Block.Text(hint, "muted"))
        }
        if (layout.showPos && note.f("pos").str().isNotEmpty()) add(Block.Badge(note.f("pos").str()))
    }
    // The front (blanked sentence, hint, badge) stays on screen above the back once revealed, so the
    // back adds only the word and what the hint lacked.
    override fun back(note: Note, layout: CardLayout) = buildList<Block> {
        val c = firstExampleWith(note)
        val usedTr = c != null && exampleVi(note, c.index).isNotEmpty()
        val usedVi = !usedTr && note.f("vi").str().isNotEmpty()
        val usedEn = !usedTr && !usedVi
        addAll(wordHeader(note, layout, skipPos = true))
        addAll(detailBlocks(note, layout, skipExamples = true, skipVi = usedVi, skipEn = usedEn))
    }
    override fun expected(note: Note) = clozeExpected(note)
    override fun speakBack(note: Note) = firstExampleWith(note)?.sentence
}

private object ListenTemplate : TemplateDef {
    override val id = "listen"
    override val label = "Nghe và gõ từ"
    override val description = "Nghe câu ví dụ, gõ từ còn thiếu. Luyện tai cho phần Nghe của TOEIC."
    override val mode = AnswerMode.TYPE
    override fun applies(note: Note) = note.f("word").str().isNotEmpty() && firstExampleWith(note) != null
    override fun front(note: Note, layout: CardLayout): List<Block> {
        val c = firstExampleWith(note)!!
        return listOf(Block.Listen(c.sentence), Block.Quote(c.cloze.text))
    }
    // After the answer: the word, the whole sentence with the word highlighted and translated, then the details.
    override fun back(note: Note, layout: CardLayout): List<Block> {
        val c = firstExampleWith(note)!!
        return wordHeader(note, layout) + exampleBlock(note, c.sentence, c.index) + detailBlocks(note, layout, skipExamples = true)
    }
    override fun expected(note: Note) = clozeExpected(note)
    override fun speakFront(note: Note) = firstExampleWith(note)?.sentence
    override fun speakBack(note: Note) = note.f("word").str()
}

object Vocab : NoteTypeDef {
    override val id = "vocab"
    override val label = "Từ vựng"
    override val fields = listOf(
        FieldDef("word", "Từ", "text", required = true, maxLength = 80),
        FieldDef("ipa", "Phiên âm IPA", "text", maxLength = 80),
        FieldDef("pos", "Loại từ", "text", maxLength = 30),
        FieldDef("vi", "Nghĩa tiếng Việt", "text", maxLength = 300),
        FieldDef("phrases", "Cụm ngắn theo nghĩa", "list", maxLength = PHRASE_LINE_MAX, placeholder = "Mỗi dòng một cụm 3-5 từ: cụm tiếng Anh | nghĩa\nví dụ: accommodate 200 guests | chứa được 200 khách"),
        FieldDef("en", "Định nghĩa tiếng Anh", "longtext", maxLength = 400),
        FieldDef("examples", "Ví dụ", "list", maxLength = 300),
        FieldDef("examplesVi", "Dịch ví dụ", "list", maxLength = 300, placeholder = "Mỗi dòng dịch một ví dụ, cùng thứ tự"),
        FieldDef("mnemonic", "Mẹo nhớ", "longtext", maxLength = 300),
        FieldDef("notes", "Ghi chú của tôi", "longtext", maxLength = 500, placeholder = "Điều bạn hay nhầm, cách dùng, từ hay đi kèm…"),
    )
    override val templates: List<TemplateDef> = listOf(Recognize, Recall, ClozeTemplate, ListenTemplate)
    override fun title(note: Note) = note.f("word").str()
    override fun subtitle(note: Note) = note.f("vi").str().ifEmpty { note.f("en").str() }
    override fun searchText(note: Note) =
        (listOf(note.f("word").str(), note.f("vi").str(), note.f("en").str()) + note.f("phrases").items() + note.f("examples").items() + note.f("examplesVi").items() + note.f("notes").str() + note.tags).joinToString(" ").lowercase()
}

// ------------------------------------------------------------------ grammar (TOEIC Part 5/6 patterns)

/** Where [answer] occurs in [sentence] as whole words, ignoring case: start until end (exclusive), or null. No inflection matching. */
fun findExact(sentence: String, answer: String): Pair<Int, Int>? {
    val a = answer.trim()
    if (a.isEmpty()) return null
    val body = escapeRe(a).replace(Regex("\\s+"), "\\\\s+")
    val m = Regex("(?<![A-Za-z0-9'])$body(?![A-Za-z0-9'])", RegexOption.IGNORE_CASE).find(sentence) ?: return null
    return m.range.first to m.range.last + 1
}

/** The sentence with the answer blanked, and where the answer was. */
private fun grammarCloze(n: Note): Pair<String, Pair<Int, Int>>? {
    val s = n.f("sentence").str()
    val at = findExact(s, n.f("answer").str()) ?: return null
    return (s.substring(0, at.first) + "_____" + s.substring(at.second)) to at
}

private object GrammarFill : TemplateDef {
    override val id = "fill"
    override val label = "Điền từ vào câu"
    override val description = "Câu TOEIC Part 5 che mất đáp án; gõ lại từ đúng, lý do hiện ở mặt sau."
    override val mode = AnswerMode.TYPE
    override fun applies(note: Note) = grammarCloze(note) != null
    override fun front(note: Note, layout: CardLayout) = buildList<Block> {
        grammarCloze(note)?.let { add(Block.Quote(it.first)) }
        if (note.f("topic").str().isNotEmpty()) add(Block.Badge(note.f("topic").str()))
    }
    // The blanked sentence stays above the back, so the back shows the answer, the full sentence and why.
    override fun back(note: Note, layout: CardLayout) = buildList<Block> {
        add(Block.Title(note.f("answer").str()))
        add(Block.Example(note.f("sentence").str(), grammarCloze(note)?.second, note.f("translation").str().ifEmpty { null }))
        if (note.f("rule").str().isNotEmpty()) add(Block.Text("Quy tắc: ${note.f("rule").str()}"))
    }
    override fun expected(note: Note) = listOf(note.f("answer").str())
    override fun speakBack(note: Note) = note.f("sentence").str().ifEmpty { null }
}

object Grammar : NoteTypeDef {
    override val id = "grammar"
    override val label = "Ngữ pháp"
    override val fields = listOf(
        FieldDef("sentence", "Câu đầy đủ (đã có đáp án đúng)", "text", required = true, maxLength = 300),
        FieldDef("answer", "Đáp án (từ/cụm bị che)", "text", required = true, maxLength = 80),
        FieldDef("topic", "Chủ đề", "text", maxLength = 40),
        FieldDef("translation", "Nghĩa của câu", "text", maxLength = 300),
        FieldDef("rule", "Quy tắc / vì sao đáp án này đúng", "longtext", maxLength = 300),
    )
    override val templates: List<TemplateDef> = listOf(GrammarFill)
    override fun title(note: Note) = note.f("sentence").str()
    override fun subtitle(note: Note) = listOf(note.f("topic").str(), note.f("answer").str()).filter { it.isNotEmpty() }.joinToString(" · ")
    override fun searchText(note: Note) =
        (listOf(note.f("sentence").str(), note.f("answer").str(), note.f("topic").str(), note.f("translation").str(), note.f("rule").str()) + note.tags).joinToString(" ").lowercase()
}

// ------------------------------------------------------------------ pattern (a grammar rule or trap, with sentences to practise it)

/**
 * One practice sentence of a grammar pattern (port of shared/notetypes.ts `parsePatternItem`):
 * `sentence with [answer] | wrong / wrong | meaning`. [at] = start until end (exclusive) of the answer in [sentence].
 */
data class PatternItem(val sentence: String, val answer: String, val at: Pair<Int, Int>, val blanked: String, val wrong: List<String>, val vi: String)

const val PATTERN_ITEM_MAX = 300

fun parsePatternItem(line: String): PatternItem? {
    val parts = line.split("|").map { it.replace(SPACES, " ").trim() }
    val raw = parts.getOrElse(0) { "" }
    val open = raw.indexOf('[')
    if (open < 0) return null
    val close = raw.indexOf(']', open + 1)
    if (close < 0 || raw.indexOf('[', open + 1) >= 0 || raw.indexOf(']', close + 1) >= 0) return null
    val answer = raw.substring(open + 1, close).trim()
    if (answer.isEmpty()) return null
    val before = raw.substring(0, open)
    val after = raw.substring(close + 1)
    val seen = hashSetOf(normalizeAnswer(answer))
    val wrong = ArrayList<String>()
    for (w in parts.getOrElse(1) { "" }.split("/").map { it.trim() }) {
        val k = normalizeAnswer(w)
        if (k.isEmpty() || !seen.add(k)) continue
        wrong += w
    }
    return PatternItem(before + answer + after, answer, before.length to before.length + answer.length, before + "_____" + after, wrong, parts.drop(2).joinToString(" | ").trim())
}

fun patternItems(note: Note): List<PatternItem> = note.fields["items"].items().mapNotNull(::parsePatternItem)

/** The options a fill card shows, in code-unit order of their lower case (the same order as the web app). */
fun patternOptions(item: PatternItem): List<String> =
    if (item.wrong.isEmpty()) emptyList() else (listOf(item.answer) + item.wrong).sortedWith { a, b -> a.lowercase().compareTo(b.lowercase()) }

private fun spotSentence(item: PatternItem) = item.sentence.substring(0, item.at.first) + item.wrong[0] + item.sentence.substring(item.at.second)

private fun firstItem(n: Note) = patternItems(n).firstOrNull()
private fun firstTrapItem(n: Note) = patternItems(n).firstOrNull { it.wrong.isNotEmpty() }

private fun patternBadge(n: Note): List<Block> = n.f("topic").str().let { if (it.isNotEmpty()) listOf(Block.Badge(it)) else emptyList() }

private fun patternExplain(n: Note): List<Block> = buildList {
    if (n.f("title").str().isNotEmpty()) add(Block.Text("Bẫy: ${n.f("title").str()}", "muted"))
    if (n.f("rule").str().isNotEmpty()) add(Block.Text(n.f("rule").str(), "strong"))
    if (n.f("signals").str().isNotEmpty()) add(Block.Text("Dấu hiệu: ${n.f("signals").str()}"))
    if (n.f("formula").str().isNotEmpty()) add(Block.Text(n.f("formula").str(), "muted"))
    val why = n.f("why").items()
    if (why.isNotEmpty()) add(Block.Fold("Vì sao không phải…", why.joinToString("\n")))
    if (n.f("tip").str().isNotEmpty()) add(Block.Memo(n.f("tip").str()))
}

private fun itemExample(it: PatternItem) = Block.Example(it.sentence, it.at, it.vi.ifEmpty { null })

private object PatternFill : TemplateDef {
    override val id = "fill"
    override val label = "Điền câu theo bẫy"
    override val description = "Mỗi lần ôn là một câu khác của cùng một bẫy: gõ đáp án đúng trong các lựa chọn, quy tắc hiện ở mặt sau."
    override val mode = AnswerMode.TYPE
    override fun applies(note: Note) = firstItem(note) != null
    override fun front(note: Note, layout: CardLayout) = buildList<Block> {
        val it = firstItem(note)!!
        addAll(patternBadge(note))
        add(Block.Quote(it.blanked))
        val opts = patternOptions(it)
        if (opts.isNotEmpty()) add(Block.Text(opts.joinToString(" · "), "muted"))
    }
    override fun back(note: Note, layout: CardLayout) = buildList<Block> {
        val it = firstItem(note)!!
        add(Block.Title(it.answer))
        add(itemExample(it))
        addAll(patternExplain(note))
    }
    override fun expected(note: Note) = listOf(firstItem(note)?.answer ?: "")
    override fun speakBack(note: Note) = firstItem(note)?.sentence
}

private object PatternRule : TemplateDef {
    override val id = "rule"
    override val label = "Nhớ quy tắc"
    override val description = "Thấy câu hỏi về dấu hiệu, tự nhớ lại quy tắc rồi tự chấm."
    override val mode = AnswerMode.FLIP
    override fun applies(note: Note) = note.f("ask").str().isNotEmpty() && note.f("rule").str().isNotEmpty()
    override fun front(note: Note, layout: CardLayout) = patternBadge(note) + Block.Text(note.f("ask").str(), "strong")
    override fun back(note: Note, layout: CardLayout) = buildList<Block> {
        add(Block.Text(note.f("rule").str(), "strong"))
        if (note.f("formula").str().isNotEmpty()) add(Block.Text(note.f("formula").str(), "muted"))
        firstItem(note)?.let { add(itemExample(it)) }
        if (note.f("tip").str().isNotEmpty()) add(Block.Memo(note.f("tip").str()))
    }
    override fun speakBack(note: Note) = firstItem(note)?.sentence
}

private object PatternSpot : TemplateDef {
    override val id = "spot"
    override val label = "Tìm lỗi sai"
    override val description = "Câu chứa đúng một lỗi theo bẫy: tìm chỗ sai và gõ lại từ đúng."
    override val mode = AnswerMode.TYPE
    override fun applies(note: Note) = firstTrapItem(note) != null
    override fun front(note: Note, layout: CardLayout) = buildList<Block> {
        val it = firstTrapItem(note)!!
        addAll(patternBadge(note))
        add(Block.Quote(spotSentence(it)))
        add(Block.Text("Câu có một chỗ sai. Gõ lại từ đúng thay cho chỗ sai.", "muted"))
    }
    override fun back(note: Note, layout: CardLayout) = buildList<Block> {
        val it = firstTrapItem(note)!!
        add(Block.Title(it.answer))
        add(Block.Text("Sai: ${it.wrong[0]} → Đúng: ${it.answer}"))
        add(itemExample(it))
        addAll(patternExplain(note))
    }
    override fun expected(note: Note) = listOf(firstTrapItem(note)?.answer ?: "")
    override fun speakBack(note: Note) = firstTrapItem(note)?.sentence
}

object Pattern : NoteTypeDef {
    override val id = "pattern"
    override val label = "Bẫy ngữ pháp"
    override val fields = listOf(
        FieldDef("title", "Tên bẫy", "text", required = true, maxLength = 80),
        FieldDef("topic", "Chủ điểm", "text", maxLength = 40),
        FieldDef("ask", "Câu hỏi nhớ quy tắc", "longtext", maxLength = 200),
        FieldDef("signals", "Dấu hiệu nhận biết", "text", maxLength = 160),
        FieldDef("rule", "Quy tắc", "longtext", required = true, maxLength = 300),
        FieldDef("formula", "Công thức", "text", maxLength = 120),
        FieldDef(
            "items", "Câu luyện", "list", required = true, maxLength = PATTERN_ITEM_MAX,
            placeholder = "Mỗi dòng một câu: câu có [đáp án] | sai 1 / sai 2 / sai 3 | nghĩa\nví dụ: We will wait until he [returns]. | will return / returned | Chúng tôi sẽ đợi đến khi anh ấy về.",
        ),
        FieldDef("why", "Vì sao không phải…", "list", maxLength = 160, placeholder = "Mỗi dòng giải thích một lựa chọn sai"),
        FieldDef("tip", "Mẹo nhớ", "longtext", maxLength = 200),
    )
    override val templates: List<TemplateDef> = listOf(PatternFill, PatternRule, PatternSpot)
    override fun title(note: Note) = note.f("title").str()
    override fun subtitle(note: Note) = listOf(note.f("topic").str(), "${patternItems(note).size} câu").filter { it.isNotEmpty() }.joinToString(" · ")
    override fun searchText(note: Note) =
        (listOf(note.f("title").str(), note.f("topic").str(), note.f("ask").str(), note.f("signals").str(), note.f("rule").str(), note.f("formula").str()) +
            note.f("items").items() + note.f("why").items() + note.f("tip").str() + note.tags).joinToString(" ").lowercase()
}

/** Port of `studyPattern`: the usable sentence at [reps] mod (their number) moves to the front of `items`. */
private fun studyPattern(note: Note, templateId: String, reps: Int): Note {
    val lines = note.fields["items"].items()
    val usable = lines.filter { l -> parsePatternItem(l)?.let { templateId != "spot" || it.wrong.isNotEmpty() } == true }
    if (usable.size < 2) return note
    val pick = usable[((reps % usable.size) + usable.size) % usable.size]
    val i = lines.indexOf(pick)
    return note.copy(fields = note.fields + ("items" to FieldValue.Items(listOf(pick) + lines.subList(0, i) + lines.subList(i + 1, lines.size))))
}

// ------------------------------------------------------------------ test (one practice test's result; makes no cards)

/** A practice test the learner logged on the web app: right/total per part and why answers were wrong. It makes no cards. */
object TestResultType : NoteTypeDef {
    override val id = "test"
    override val label = "Bài làm thử"
    override val fields = listOf(
        FieldDef("name", "Tên bài", "text", required = true, maxLength = 80),
        FieldDef("date", "Ngày làm (YYYY-MM-DD)", "text", maxLength = 10),
        FieldDef("p5", "Part 5 đúng/tổng", "text", maxLength = 9),
        FieldDef("p6", "Part 6 đúng/tổng", "text", maxLength = 9),
        FieldDef("p7", "Part 7 đúng/tổng", "text", maxLength = 9),
        FieldDef("lc", "Listening đúng/tổng", "text", maxLength = 9),
        FieldDef("minutes", "Số phút làm RC", "text", maxLength = 3),
        FieldDef("v", "Sai vì từ vựng", "text", maxLength = 3),
        FieldDef("g", "Sai vì ngữ pháp", "text", maxLength = 3),
        FieldDef("p", "Sai vì không nhận ra diễn đạt lại", "text", maxLength = 3),
        FieldDef("t", "Sai vì hết giờ / vội", "text", maxLength = 3),
    )
    override val templates: List<TemplateDef> = emptyList()
    override fun title(note: Note) = note.f("name").str()
    override fun subtitle(note: Note) = note.f("date").str()
    override fun searchText(note: Note) = listOf(note.f("name").str(), note.f("date").str()).joinToString(" ").lowercase()
}

// ------------------------------------------------------------------ the library's view of a whole note ("Xem")

/** What the view says in place of the hidden part when it is covered (port of shared/notetypes.ts COVER_NOTE). */
val COVER_NOTE: Map<String, String> = mapOf(
    "vocab" to "Nghĩa đang được che. Nhớ thử nghĩa của từ rồi bỏ che để kiểm tra.",
    "pattern" to "Đáp án và quy tắc đang được che. Tự điền từng câu rồi bỏ che để kiểm tra.",
    "grammar" to "Đáp án đang được che. Tự điền rồi bỏ che để kiểm tra.",
)

private fun vocabView(n: Note, covered: Boolean): List<Block> = buildList {
    val word = n.f("word").str()
    add(Block.Title(word))
    if (n.f("pos").str().isNotEmpty()) add(Block.Badge(n.f("pos").str()))
    if (n.f("ipa").str().isNotEmpty()) add(Block.Ipa(n.f("ipa").str()))
    if (word.isNotEmpty()) add(Block.Speak(word))
    val vi = n.f("vi").str()
    val en = n.f("en").str()
    val examples = n.f("examples").items()
    val phrases = phraseBlocks(n)
    if (covered) {
        add(Block.Text(COVER_NOTE.getValue("vocab"), "muted"))
        // The English side only: the phrase and sentence translations would give the meaning away.
        if (phrases.isNotEmpty()) { add(Block.Label("Cụm ngắn")); phrases.forEach { b -> add(if (b is Block.Example) Block.Example(b.text, b.at, phrase = true) else b) } }
        if (examples.isNotEmpty()) { add(Block.Label("Ví dụ")); examples.forEach { e -> add(Block.Example(e, findWord(e, word))) } }
        return@buildList
    }
    if (vi.isNotEmpty() || en.isNotEmpty()) { add(Block.Label("Nghĩa")); add(Block.Text(vi.ifEmpty { en }, "strong")) }
    if (phrases.isNotEmpty()) { add(Block.Label("Cụm ngắn")); addAll(phrases) }
    if (examples.isNotEmpty()) { add(Block.Label("Ví dụ")); examples.forEachIndexed { i, e -> add(exampleBlock(n, e, i)) } }
    if (n.f("mnemonic").str().isNotEmpty()) add(Block.Memo(n.f("mnemonic").str()))
    if (n.f("notes").str().isNotEmpty()) { add(Block.Label("Ghi chú của tôi")); add(Block.Text(n.f("notes").str())) }
    if (vi.isNotEmpty() && en.isNotEmpty()) add(Block.Fold(EN_LABEL, en))
}

private fun patternView(n: Note, covered: Boolean): List<Block> = buildList {
    val items = patternItems(n)
    addAll(patternBadge(n))
    add(Block.Title(n.f("title").str()))
    if (n.f("ask").str().isNotEmpty()) add(Block.Text(n.f("ask").str()))
    if (covered) {
        add(Block.Text(COVER_NOTE.getValue("pattern"), "muted"))
        if (items.isNotEmpty()) add(Block.Label("Câu luyện (${items.size})"))
        for (it in items) {
            add(Block.Quote(it.blanked))
            val opts = patternOptions(it)
            if (opts.isNotEmpty()) add(Block.Text(opts.joinToString(" · "), "muted"))
        }
        return@buildList
    }
    val rule = n.f("rule").str()
    val signals = n.f("signals").str()
    val formula = n.f("formula").str()
    if (rule.isNotEmpty() || signals.isNotEmpty() || formula.isNotEmpty()) add(Block.Label("Quy tắc"))
    if (rule.isNotEmpty()) add(Block.Text(rule, "strong"))
    if (signals.isNotEmpty()) add(Block.Text("Dấu hiệu: $signals"))
    if (formula.isNotEmpty()) add(Block.Text(formula, "muted"))
    if (items.isNotEmpty()) add(Block.Label("Câu luyện (${items.size})"))
    for (it in items) add(itemExample(it).copy(wrong = it.wrong))
    val why = n.f("why").items()
    if (why.isNotEmpty()) { add(Block.Label("Vì sao không phải…")); why.forEach { add(Block.Text(it)) } }
    if (n.f("tip").str().isNotEmpty()) add(Block.Memo(n.f("tip").str()))
}

private fun grammarView(n: Note, covered: Boolean): List<Block> = buildList {
    val c = grammarCloze(n)
    if (n.f("topic").str().isNotEmpty()) add(Block.Badge(n.f("topic").str()))
    if (covered) {
        add(Block.Quote(c?.first ?: n.f("sentence").str()))
        add(Block.Text(COVER_NOTE.getValue("grammar"), "muted"))
        return@buildList
    }
    add(Block.Title(n.f("answer").str()))
    add(Block.Example(n.f("sentence").str(), c?.second, n.f("translation").str().ifEmpty { null }))
    if (n.f("rule").str().isNotEmpty()) { add(Block.Label("Quy tắc")); add(Block.Text(n.f("rule").str())) }
}

/**
 * The whole note as the library shows it when the learner opens it to read ("Xem"); port of shared/notetypes.ts
 * `noteView`, pinned by shared/vectors/views.json. [covered] hides what the learner should recall.
 */
fun noteView(note: Note, covered: Boolean = false): List<Block> = when (note.type) {
    "vocab" -> vocabView(note, covered)
    "pattern" -> patternView(note, covered)
    "grammar" -> grammarView(note, covered)
    else -> emptyList()
}

/** Note types that hold learning material (shown in the library, counted as words); a test result is not. */
fun isMaterial(note: Note) = note.type != "test"

val NOTE_TYPES: Map<String, NoteTypeDef> = mapOf(Vocab.id to Vocab, Grammar.id to Grammar, Pattern.id to Pattern, TestResultType.id to TestResultType)

fun noteType(id: String): NoteTypeDef? = NOTE_TYPES[id]
fun template(typeId: String, templateId: String): TemplateDef? = NOTE_TYPES[typeId]?.templates?.firstOrNull { it.id == templateId }

/** Templates that should exist for [note] given the learner's choices and the note's content. */
fun wantedTemplates(note: Note, chosen: Map<String, List<String>>?): List<String> {
    val def = NOTE_TYPES[note.type] ?: return emptyList()
    val ids = chosen?.get(note.type) ?: def.templates.map { it.id }
    return def.templates.filter { it.id in ids && it.applies(note) }.map { it.id }
}
