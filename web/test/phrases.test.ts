import { describe, expect, it } from "vitest";
import { DEFAULT_PREFS, type Note } from "@shared/model.ts";
import { rotateExamples } from "@shared/hints.ts";
import { typingTarget } from "@shared/confusables.ts";
import { checkTyped, parsePhrase, phraseBlocks, phrasesOf, studyNote, template, type Block } from "@shared/notetypes.ts";

const L = DEFAULT_PREFS.layout;
const note = (fields: Note["fields"]): Note => ({ id: "n1", type: "vocab", deckId: "d", createdAt: 0, updatedAt: 0, fields });
const acc = note({
  word: "accommodate",
  pos: "verb",
  vi: "(chứa) chứa được; (dịch vụ) đáp ứng; (công việc) tạo điều kiện",
  phrases: ["accommodate 200 guests | chứa được 200 khách", "accommodate a request | đáp ứng một yêu cầu", "She accommodates new staff | tạo điều kiện cho nhân viên mới"],
  examples: ["The hotel can accommodate a large group of tourists."],
  examplesVi: ["Khách sạn có thể chứa một đoàn du khách lớn."],
});
const cloze = template("vocab", "cloze")!;

describe("phrases", () => {
  it("parses `phrase | meaning`, the meaning being optional", () => {
    expect(parsePhrase("  accommodate   200 guests | chứa được   200 khách ")).toEqual({ text: "accommodate 200 guests", vi: "chứa được 200 khách" });
    expect(parsePhrase("accommodate a request")).toEqual({ text: "accommodate a request", vi: "" });
    expect(parsePhrase("   |  chỉ có nghĩa")).toBeNull();
  });
  it("keeps only phrases that contain the word, so every card can be blanked", () => {
    const n = note({ word: "accommodate", phrases: ["welcome 200 guests | chào đón", "accommodates 200 guests | chứa", "", "accommodate"] });
    expect(phrasesOf(n).map((p) => p.text)).toEqual(["accommodates 200 guests", "accommodate"]);
    expect(phrasesOf(note({ word: "accommodate" }))).toEqual([]);
  });
});

describe("the fill-in-the-blank card asks one meaning at a time", () => {
  const front = (reps: number) => cloze.front(studyNote(acc, "cloze", reps), L);

  it("turns the phrases one review after another, by the card's review count, and wraps around", () => {
    expect(front(0)).toContainEqual({ k: "quote", text: "_____ 200 guests" });
    expect(front(1)).toContainEqual({ k: "quote", text: "_____ a request" });
    expect(front(2)).toContainEqual({ k: "quote", text: "She _____ new staff" });
    expect(front(3)).toEqual(front(0));
  });
  it("points at the meaning of that phrase, not at every meaning of the word", () => {
    expect(front(1)).toContainEqual({ k: "text", text: "đáp ứng một yêu cầu" });
    expect(front(1).some((b) => b.k === "text" && b.text.includes("công việc"))).toBe(false);
  });
  it("accepts the headword and the form the phrase uses; the hint spells the headword", () => {
    const n = studyNote(acc, "cloze", 2);
    const exp = cloze.expected!(n);
    expect(exp).toEqual(["accommodate", "accommodates"]);
    expect(checkTyped("accommodates", exp)).toBe("correct");
    expect(checkTyped("accommodate", exp)).toBe("correct");
    expect(typingTarget(exp)).toEqual({ word: "accommodate", ending: "s" });
  });
  it("the answer side lists every phrase, then the full example", () => {
    const back = cloze.back(studyNote(acc, "cloze", 1), L);
    const ex = back.filter((b): b is Extract<Block, { k: "example" }> => b.k === "example");
    expect(ex.map((b) => [b.text, !!b.phrase])).toEqual([
      ["accommodate 200 guests", true], ["accommodate a request", true], ["She accommodates new staff", true],
    ]);
    expect(ex[1].vi).toBe("đáp ứng một yêu cầu");
    expect(ex[0].at).toEqual([0, 11]);
  });
  it("the recognize and recall answers show the phrases too, before the full examples", () => {
    // Recognize already shows its phrase on the front (which stays above the answer), so the answer lists the others.
    const kinds = (id: string) => template("vocab", id)!.back(acc, L).filter((b) => b.k === "example").map((b) => (b as { phrase?: true }).phrase === true);
    expect(kinds("recognize")).toEqual([true, true, false]);
    expect(kinds("recall")).toEqual([true, true, true, false]);
  });
  it("other templates and notes without phrases are shown as they are", () => {
    expect(studyNote(acc, "listen", 1)).toBe(acc);
    expect(studyNote(acc, "recall", 0)).toBe(acc);
    expect(studyNote(note({ word: "lend", phrases: ["lend me a pen | cho mượn"] }), "recognize", 3).fields.phrases).toEqual(["lend me a pen | cho mượn"]);
    const plain = note({ word: "accommodate", examples: ["We accommodate guests."] });
    expect(studyNote(plain, "cloze", 4)).toBe(plain);
    expect(studyNote({ ...acc, type: "grammar" }, "cloze", 1).fields).toBe(acc.fields);
    expect(cloze.front(plain, L)).toEqual(cloze.front(studyNote(plain, "cloze", 4), L));
  });
  it("a phrase without a meaning never lets old translations slide onto it", () => {
    const n = note({ word: "accommodate", phrases: ["accommodate 200 guests"], vi: "chứa được", examples: ["Rooms accommodate guests."], examplesVi: ["Phòng chứa khách."] });
    const v = studyNote(n, "cloze", 0);
    expect(cloze.front(v, L)).toContainEqual({ k: "text", text: "chứa được", tone: "muted" });
    expect(v.fields.examplesVi).toEqual([]);
  });
  it("the stored note is not changed", () => {
    studyNote(acc, "cloze", 1);
    expect(acc.fields.examples).toEqual(["The hotel can accommodate a large group of tourists."]);
  });
});

describe("recognize and recall cards show one phrase, a different one each review", () => {
  const recognize = template("vocab", "recognize")!;
  const recall = template("vocab", "recall")!;
  const ex = (bs: Block[]) => bs.filter((b): b is Extract<Block, { k: "example" }> => b.k === "example");

  it("recognize: the word, then one phrase with the word highlighted and no translation", () => {
    const f = recognize.front(studyNote(acc, "recognize", 1), L);
    expect(f[0]).toEqual({ k: "title", text: "accommodate" });
    expect(ex(f)).toEqual([{ k: "example", text: "accommodate a request", at: [0, 11], phrase: true }]);
    expect(f.some((b) => b.k === "text")).toBe(false);
  });
  it("turns by review count and wraps around", () => {
    const phraseAt = (reps: number) => ex(recognize.front(studyNote(acc, "recognize", reps), L))[0].text;
    expect([0, 1, 2, 3].map(phraseAt)).toEqual(["accommodate 200 guests", "accommodate a request", "She accommodates new staff", "accommodate 200 guests"]);
  });
  it("recognize answer: that phrase's meaning first, then the general meaning, then the other phrases", () => {
    const b = recognize.back(studyNote(acc, "recognize", 1), L);
    expect(b.slice(0, 3)).toEqual([
      { k: "badge", text: "verb" },
      { k: "text", text: "đáp ứng một yêu cầu", tone: "strong" },
      { k: "text", text: "Nghĩa chung: (chứa) chứa được; (dịch vụ) đáp ứng; (công việc) tạo điều kiện" },
    ]);
    expect(ex(b).filter((e) => e.phrase).map((e) => e.text)).toEqual(["accommodate 200 guests", "She accommodates new staff"]);
  });
  it("recall: asks the phrase's own meaning, the general meaning muted under it, never the English phrase", () => {
    const f = recall.front(studyNote(acc, "recall", 2), L);
    expect(f).toContainEqual({ k: "text", text: "tạo điều kiện cho nhân viên mới", tone: "strong" });
    expect(f).toContainEqual({ k: "text", text: "Nghĩa chung: (chứa) chứa được; (dịch vụ) đáp ứng; (công việc) tạo điều kiện", tone: "muted" });
    expect(JSON.stringify(f)).not.toContain("accommodate");
    expect(ex(recall.back(studyNote(acc, "recall", 2), L))[0].text).toBe("She accommodates new staff");
  });
  it("a phrase without a meaning: recall asks the whole meaning as before; recognize still shows the phrase", () => {
    const n = note({ word: "charge", pos: "noun", vi: "phí", phrases: ["a delivery charge", "in charge of sales"] });
    expect(recall.front(studyNote(n, "recall", 0), L)).toEqual([{ k: "badge", text: "noun" }, { k: "text", text: "phí", tone: "strong" }]);
    expect(ex(recognize.front(n, L))[0].text).toBe("a delivery charge");
    expect(recognize.back(n, L)[1]).toEqual({ k: "text", text: "phí", tone: "strong" });
  });
  it("with examples hidden in Settings, both cards look as they did before phrases", () => {
    const off = { ...L, showExamples: false };
    expect(ex(recognize.front(acc, off))).toEqual([]);
    expect(recall.front(acc, off)).toContainEqual({ k: "text", text: acc.fields.vi, tone: "strong" });
  });
  it("words without phrases are unchanged", () => {
    const plain = note({ word: "dedication", vi: "sự cống hiến", examples: ["Her dedication paid off."] });
    expect(recognize.front(studyNote(plain, "recognize", 5), L).map((b) => b.k)).toEqual(["title", "speak"]);
    expect(recall.front(studyNote(plain, "recall", 5), L)).toEqual([{ k: "text", text: "sự cống hiến", tone: "strong" }]);
  });
  it("keeps every stored line, unusable ones after the chosen phrase, and never changes the stored note", () => {
    const n = note({ word: "charge", vi: "phí", phrases: ["a delivery charge", "welcome to our shop | chào", "in charge of sales | phụ trách"] });
    expect(studyNote(n, "recall", 1).fields.phrases).toEqual(["in charge of sales | phụ trách", "a delivery charge", "welcome to our shop | chào"]);
    expect(n.fields.phrases).toEqual(["a delivery charge", "welcome to our shop | chào", "in charge of sales | phụ trách"]);
  });
});

describe("rotating the answer's examples", () => {
  it("leaves the phrases where they are and turns only the full sentences", () => {
    const blocks: Block[] = [
      ...phraseBlocks(acc),
      { k: "example", text: "S1" }, { k: "example", text: "S2" }, { k: "memo", text: "m" },
    ];
    const out = rotateExamples(blocks, 1).map((b) => (b.k === "memo" ? "m" : b.text));
    expect(out).toEqual(["accommodate 200 guests", "accommodate a request", "She accommodates new staff", "S2", "S1", "m"]);
  });
});
