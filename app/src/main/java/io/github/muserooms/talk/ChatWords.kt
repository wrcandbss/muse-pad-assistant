package io.github.muserooms.talk

import android.util.Log
import io.github.muserooms.muse.protocol.CommandFailure
import io.github.muserooms.service.MuseRoomsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Words that, said on their own, change the chat of the conversation: メインに戻して, 料理のチャットに切り替えて,
 * go back to the main chat. A side chat counts only with the word for a chat: リビングに切り替えて may mean a room.
 */
internal object ChatWords {
    private const val JA_START = "(えっと|あの|じゃあ|じゃ|もう|一旦|いったん)*"
    private const val JA_GO = "(戻して|もどして|戻って|もどって|戻る|戻ろう|戻りたい|切り替えて|切りかえて|きりかえて|切替えて|切替て|切り替え|切替|変えて|替えて|換えて|かえて|移動して|移って)"
    private const val JA_ASK = "(ください|下さい|お願いします|お願い|おねがい|くれますか|くれない|くれる|くれ|もらえますか|もらえる|ほしい|ね|よ)*"
    private const val EN_GO = "(please|(can|could|would|will)you(please)?)?(switch|change|go|move|return|takeme)(me|us)?(back|over)?to(the|my)?"
    private const val EN_ASK = "(please|now)*"
    private const val ZH_GO = "(请|請)?(帮我|幫我)?(切换|切換|切|换|換|返回|回)(到|回|去|至)*"

    /** The chat [said] asks for, by its name here; null when it asks for none of [chats]. */
    fun chosen(said: String, chats: ChatTargets, mainNames: Set<String> = emptySet()): String? {
        val t = EndWords.normalise(EndWords.stripWake(said))
        chats.threads.keys.firstOrNull { name -> asks(t, listOf(name), chatWord = "") }?.let { return it }
        return ChatTargets.MAIN.takeIf { asks(t, MAIN + mainNames, chatWord = "?") }
    }

    /** [chatWord]: "?" when the word for a chat may be left out. */
    private fun asks(t: String, names: Collection<String>, chatWord: String): Boolean {
        val name = names.map(EndWords::normalise).filter { it.isNotEmpty() }.joinToString("|", "(", ")") { Regex.escape(it) }
        return listOf(
            "$JA_START$name(の)?((サイド)?チャット)$chatWord(に|へ)?$JA_GO$JA_ASK",
            "$EN_GO$name((side)?chat)$chatWord$EN_ASK",
            "$EN_GO((side)?chat)$name$EN_ASK",
            "$ZH_GO$name(的)?((分支)?(聊天|对话|對話))$chatWord(吧)?",
        ).any { Regex(it).matches(t) }
    }

    private val MAIN = listOf("メイン", "main", "主聊天", "主对话", "主對話")
}

/** Follows [ChatWords] in a conversation: the device changes the chat itself, whether or not Muse runs the command. */
internal class ChatByWords(
    private val scope: CoroutineScope,
    private val state: StateFlow<MuseRoomsUiState>,
    private val chat: ChatController,
    private val move: ChatMove,
    private val mainNames: () -> Set<String>,
) {
    /** True when [said] is taken: the conversation is on its way to that chat. */
    fun take(said: String): Boolean {
        val chats = state.value.chats ?: return false
        val name = ChatWords.chosen(said, chats, mainNames()) ?: return false
        if (!move.moves(name)) return false
        val owner = state.value.pairedOwnerKey
        scope.launch {
            try {
                move.follow(chat.changeChat(owner, name, ChatAction.SELECT, session = null).selected)
            } catch (e: CommandFailure) {
                Log.w("MuseRoomsChat", "The chat asked for was not chosen: ${e.code}")
            }
        }
        return true
    }
}
