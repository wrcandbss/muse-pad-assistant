package io.github.muserooms.command

import io.github.muserooms.talk.AnswerTiming
import io.github.muserooms.talk.ChineseAnswers

/**
 * The owner's answer to a question on the screen (Muse reading the iPhone's notices, a widget
 * reaching a host): no, yes this time, or yes from now on. While a question shows, words said in
 * the conversation answer it too ([answerByVoice]).
 */
object OwnerAsk {
    enum class Answer { ONCE, ALWAYS, DENY }

    /** The question on screen, which takes an answer said aloud; null when none shows. */
    @Volatile var voiceTarget: ((Answer) -> Unit)? = null
        set(value) { field = value; if (value != null) timing.asked() }

    /** Words from before a question came up do not answer it. */
    internal val timing = AnswerTiming { System.nanoTime() / 1_000_000 }

    /** An answer said in the conversation while a question shows; true if it was one. */
    fun answerByVoice(said: String): Boolean {
        val target = voiceTarget ?: return false
        val answer = voiceAnswer(said)?.takeIf { timing.counts() } ?: return false
        android.os.Handler(android.os.Looper.getMainLooper()).post { target(answer) }
        return true
    }

    /** What the owner's words answer, or null if they are about something else. */
    internal fun voiceAnswer(said: String): Answer? {
        val t = said.filterNot { it.isWhitespace() || it in "、。，,.!！?？「」" }.lowercase()
        if (t.isEmpty() || t.length > 24) return null
        ChineseAnswers.permission(t)?.let { return it }
        if (t == "no" || t.startsWith("no,") || DENY_WORDS.any { it in t }) return Answer.DENY
        // Nothing but the answer: "これから出かけるね", or the request itself ("通知読んで") coming late, is no yes.
        if (!ONLY_AN_ANSWER.matches(t) || ONCE_WORDS.none { it in t }) return null
        return if (ALWAYS_WORDS.any { it in t }) Answer.ALWAYS else Answer.ONCE
    }

    /**
     * The answer to Muse's call: a yes, a no, or null when the words do not say which. Nothing is guessed: "もういいよ",
     * "今日はいいよ" and a bare "大丈夫" can mean either, and other talk is no answer, so the owner is asked again.
     * "いいよ、どうした？" is a yes; "うん、ちょっと待って" and "はい、今忙しい" put it off, which is a no.
     */
    internal fun museCallAnswer(said: String): Boolean? {
        val t = kana(said.filterNot { it.isWhitespace() || it in "、。，,.!！?？「」~〜" }.lowercase())
        val english = said.lowercase().replace('\u2019', '\'')
        if (t.isEmpty() || t.length > 30 || CANNOT_TELL.any { it in t } || ENGLISH_CANNOT_TELL.containsMatchIn(english)) return null
        if (ChineseAnswers.clearYes(t)) return true
        if (ChineseAnswers.clearNo(t)) return false
        // "問題ない" and "かまわない" hold a "ない", but say yes.
        val rest = NO_OBJECTION.fold(t) { text, word -> text.replace(word, "") }
        if (NOT_NOW_WORDS.any { it in rest } || ENGLISH_NO.containsMatchIn(english)) return false
        if (DENY_WORDS.any { it in rest }) {
            // "いや、いいよ" says both.
            val without = DENY_WORDS.fold(t) { text, word -> text.replace(word, "") }
            return if (YES_WORDS.any { it in without }) null else false
        }
        if (EITHER_WAY.any { it in t } || BARE_FINE.matches(t)) return null
        return if (YES.find(t) != null || ENGLISH_YES.find(english) != null) true else null
    }

    /**
     * The same words however the transcript writes them: katakana as hiragana, and the kanji of a
     * yes ("良いよ", "宜しく") as kana.
     */
    private fun kana(text: String): String {
        val b = StringBuilder(text.length)
        for (c in text) b.append(if (c in '\u30A1'..'\u30F6') c - 0x60 else c)
        return b.toString().replace("良い", "いい").replace("善い", "いい").replace("好い", "いい")
            .replace("宜しく", "よろしく").replace("願い", "ねがい")
    }

    private val NO_OBJECTION = listOf("問題ない", "問題なし", "構わない", "かまわない")
    private val YES_WORDS = listOf("いいよ", "いいですよ", "いいね", "いいっすよ", "ええよ", "おっけー", "どうぞ", "おねがい",
        "よろしく", "大丈夫", "うん", "はい", "了解") + NO_OBJECTION
    /** What may come before the yes. Not "今日は" or "それは": "今日はいいよ" can say no. */
    private val BEFORE_YES = listOf("へいみゅーず", "みゅーず", "もしもし", "もちろん", "全然", "ぜんぜん", "今なら", "いまなら", "今", "いま",
        "えっと", "えーと", "ああ", "あ", "おお", "お", "heymuse", "muse", "oh", "well", "ofcourse")
    private val YES = Regex(BEFORE_YES.joinToString("|", "^(?:", ")*(?:") + YES_WORDS.joinToString("|") + ")")
    /** English words are read whole, in the text with its spaces: "yesterday" and "Tokyo" say nothing. */
    private val ENGLISH_YES = Regex("^(?:(?:あ+|お+|うん|はい|oh|well|hey|muse|of course)[\\s、。，,.!！?？]*)*(?:okay|ok|yeah|sure|yes)(?![a-z])")
    private val ENGLISH_NO = Regex("\\b(?:no|nope|nah|not now|not today|later|wait|busy|can't|cannot|don't|stop|cancel|never mind)\\b")
    private val ENGLISH_CANNOT_TELL = Regex("\\b(?:not sure|don't know|no problem|no worries|why not|can't hear)\\b")
    private val CANNOT_TELL = listOf("わからない", "分からない", "聞こえない", "きこえない")
    /** Words that put it off: wait, busy, later. */
    private val NOT_NOW_WORDS = listOf("待って", "まって", "忙し", "いそがし", "無理", "むり", "あとで", "後で", "今度", "ない")
    /** Words that turn a yes word around, or may: enough, for now, but. */
    private val EITHER_WAY = listOf("もう", "今は", "いまは", "別に", "べつに", "って言", "けど", "でも", "ちょっと", "また", "but", "not")
    /** "I am fine": come on, or no thanks. "今なら大丈夫" and "大丈夫だよ" do say yes. */
    private val BARE_FINE = Regex("(?:ああ|あ|うん|へいみゅーず|みゅーず)*大丈夫(?:です)?")

    private val CALL_YES = setOf("はい", "うん", "ええ", "お願い", "お願いします", "おねがい", "おねがいします", "発信", "発信して", "かけて", "かけてください",
        "いいよ", "はいお願いします", "うんお願い", "はいかけて", "うんかけて", "ok", "okay", "オッケー", "yes", "yesplease", "sure", "callthem", "goahead")
    private val CALL_NO = setOf("いいえ", "いや", "ううん", "だめ", "ダメ", "やめて", "やめる", "やっぱりやめて", "やっぱりいい", "キャンセル", "かけないで",
        "no", "nothanks", "cancel", "don't", "stop")
    private val DENY_WORDS = listOf("拒否", "だめ", "ダメ", "駄目", "いいえ", "ううん", "いや", "嫌", "やめ", "しない",
        "読まないで", "見ないで", "断", "deny", "don't", "ノー", "のー", "結構")
    private val ALWAYS_WORDS = listOf("今後", "いつも", "常に", "ずっと", "次から", "これから", "always")
    private val ONCE_WORDS = listOf("許可", "いいよ", "いいですよ", "オッケー", "okay", "ok", "はい", "どうぞ",
        "読んで", "お願い", "うん", "ええ", "yes", "yeah", "sure", "allow")
    /** What may stand around an answer without making it something else. */
    private val AROUND_AN_ANSWER = listOf("ヘイミューズ", "heymuse", "あ", "じゃあ", "まあ", "もちろん", "今回", "一度", "のみ", "だけ", "は", "も", "で", "なら",
        "ね", "よ", "です", "します", "する", "して", "ください", "once", "it", "please", "thistime", "fromnowon")
    private val ONLY_AN_ANSWER = Regex((ALWAYS_WORDS + ONCE_WORDS + AROUND_AN_ANSWER).joinToString("|", "(?:", ")+", transform = Regex::escape))
}
