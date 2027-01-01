package io.github.muserooms.command

import io.github.muserooms.command.OwnerAsk.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnerAskTest {
    private fun answer(said: String) = OwnerAsk.voiceAnswer(said)

    @Test fun yesForThisTime() {
        for (said in listOf("許可", "いいよ", "うん、いいよ。", "はい", "どうぞ", "読んで", "OK", "Allow",
            "いいよいいよ", "あ、いいよ", "もちろんいいよ", "はい、お願いします", "許可してください", "今回だけ許可", "Yes, please", "Allow once")) {
            assertEquals(said, Answer.ONCE, answer(said))
        }
    }

    @Test fun yesForGood() {
        for (said in listOf("今後も許可", "いつもいいよ", "これからは読んでいいよ", "Always allow", "はい、今後も許可します", "次からもお願い", "Yes, always allow it")) {
            assertEquals(said, Answer.ALWAYS, answer(said))
        }
    }

    @Test fun noWinsOverYesWords() {
        for (said in listOf("拒否", "だめ", "いいえ", "ううん", "許可しない", "今後は読まないで", "やめて", "No", "Deny")) {
            assertEquals(said, Answer.DENY, answer(said))
        }
    }

    @Test fun otherTalkIsNotAnAnswer() {
        assertNull(answer("昨日の天気はどうだった？"))
        assertNull(answer("いいです"))
        assertNull(answer(""))
        assertNull(answer("Allow it now please and then tell me what came in"))
    }

    @Test fun wordsOfAnAnswerInOtherTalkAreNoAnswer() {
        for (said in listOf("これから出かけるね", "いつも通りだよ", "ずっと雨だね", "I always forget", "Tokyoの天気", "book a table",
            "はい、それで明日の天気は？", "もういいよ", "いつも", "always")) {
            assertNull(said, answer(said))
        }
    }

    @Test fun theRequestItselfComingLateIsNoAnswer() {
        for (said in listOf("LINEの通知読んで", "さっきの電話要約して、お願い", "Read my notifications please")) assertNull(said, answer(said))
    }

    private fun museCall(expected: Boolean?, vararg said: String) =
        said.forEach { assertEquals(it, expected, OwnerAsk.museCallAnswer(it)) }

    @Test fun aClearYesTakesMusesCall() = museCall(true,
        "いいよ", "いいよ！", "いい よ", "うん、いいよ", "はい", "どうぞ", "いいですよ", "うんうん", "はい、お願いします", "もちろんいいよ",
        "いいよどうした？", "いいよ、どうしたの？", "うん、なに？", "はい、何？", "良いよ、どう？", "イイヨ", "オッケー", "ええよ", "了解",
        "よろしくお願いします", "あ、いいよ", "今いいよ", "今なら大丈夫だよ", "大丈夫だよ", "全然いいよ", "ヘイミューズ、いいよ", "もしもし、はい",
        "問題ないよ", "うん、かまわないよ", "OK", "あ、OK", "OKだよ", "Sure", "Yeah sure", "Oh, sure", "Yes, go ahead")

    @Test fun aClearNoOrNotNowEndsMusesCall() = museCall(false,
        "だめ", "ダメ", "今はだめ", "いいえ", "ううん", "いや", "無理", "あとで", "いいよ、でもあとで", "大丈夫じゃない", "見ない", "結構です",
        "うん、ちょっと待って", "はい、今忙しい", "大丈夫、今忙しい", "No", "No, thanks", "Not now", "Yes, wait a moment", "I'm busy")

    @Test fun wordsThatSayNeitherAreNotGuessedAt() = museCall(null,
        // A yes word that may say no.
        "もういいよ", "モウイイヨ", "うん、もういいよ", "いいよ、もう", "もう大丈夫", "今日はいいよ", "それはいいよ", "今はいいよ", "いまはいいよ",
        "別にいいよ", "いや、いいよ", "結構いいよ", "大丈夫", "大丈夫です", "いいよって言われた", "いいよって言いたいけど",
        // Other talk, some of it with a yes word inside another word.
        "", "うーん", "音量下げて", "今日の天気は", "これはいい曲", "わからない", "聞こえないよ", "Tokyoの天気", "yesterday", "measure it", "I said ok",
        "not sure", "I don't know", "うん、昨日の話の続きなんだけど、あの映画の最後のところがすごく良くてね")

    @Test fun chineseAnswersAreWholeOnes() {
        for (t in listOf("允许一次", "允許一次", "可以。", "好的", "同意")) assertEquals(t, Answer.ONCE, answer(t))
        for (t in listOf("始终允许", "一律允許", "永远允许")) assertEquals(t, Answer.ALWAYS, answer(t))
        for (t in listOf("拒绝", "拒絕", "不可以", "不要", "不允许")) assertEquals(t, Answer.DENY, answer(t))
        for (t in listOf("可以吗？", "可以嗎", "你可以告诉我天气吗", "允许什么", "好像不对", "不可以吗")) assertNull(t, answer(t))
        for (t in listOf("好的", "好的，怎么了？", "可以", "請說")) assertEquals(t, true, OwnerAsk.museCallAnswer(t))
        for (t in listOf("不要", "等一下", "好的，等一下", "现在很忙", "取消")) assertEquals(t, false, OwnerAsk.museCallAnswer(t))
        for (t in listOf("可以吗", "好像不对")) assertNull(t, OwnerAsk.museCallAnswer(t))
    }
}
