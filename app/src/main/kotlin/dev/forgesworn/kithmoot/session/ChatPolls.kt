package dev.forgesworn.kithmoot.session

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal const val MAX_CHAT_POLL_OPTIONS = 8
internal const val MAX_CHAT_POLL_QUESTION_LENGTH = 180
internal const val MAX_CHAT_POLL_OPTION_LENGTH = 100

sealed interface ChatPoll {
    data class Open(val question: String, val options: List<String>) : ChatPoll
    data class Vote(val poll: MessageRef, val option: Int) : ChatPoll
}

private fun JsonElement?.stringValue(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The whitespace trimmed by the web client's String.trim(). */
internal fun trimPollText(value: String): String = value.trim {
    it in '\u0009'..'\u000D' || it in '\u2000'..'\u200A' || it in
        " \u00A0\u1680\u2028\u2029\u202F\u205F\u3000\uFEFF"
}

private fun pollLine(value: String?, limit: Int): String? = value?.let(::trimPollText)?.takeIf { line ->
    line.length in 1..limit && line.none { it <= '\u001F' || it == '\u007F' || it == '\u2028' || it == '\u2029' }
}

internal fun parseChatPoll(value: JsonElement?): ChatPoll? {
    val raw = value as? JsonObject ?: return null
    return when (raw["kind"].stringValue()) {
        "open" -> {
            val question = pollLine(raw["question"].stringValue(), MAX_CHAT_POLL_QUESTION_LENGTH) ?: return null
            val options = raw["options"] as? JsonArray ?: return null
            if (options.size !in 2..MAX_CHAT_POLL_OPTIONS) return null
            val labels = options.map { pollLine(it.stringValue(), MAX_CHAT_POLL_OPTION_LENGTH) ?: return null }
            ChatPoll.Open(question, labels).takeIf { labels.toSet().size == labels.size }
        }
        "vote" -> {
            val poll = parseMessageRef(raw["poll"]) ?: return null
            val number = (raw["option"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toDoubleOrNull()
                ?: return null
            val index = number.toInt()
            if (index in 0 until MAX_CHAT_POLL_OPTIONS && index.toDouble() == number) ChatPoll.Vote(poll, index) else null
        }
        else -> null
    }
}

internal fun ChatPoll.toJson(): JsonObject = buildJsonObject {
    when (val poll = this@toJson) {
        is ChatPoll.Open -> {
            put("kind", "open")
            put("question", poll.question)
            put("options", JsonArray(poll.options.map { JsonPrimitive(it) }))
        }
        is ChatPoll.Vote -> {
            put("kind", "vote")
            put("poll", poll.poll.toJson())
            put("option", poll.option)
        }
    }
}

internal fun chatPollFallback(poll: ChatPoll): String = when (poll) {
    is ChatPoll.Open -> (listOf(poll.question) + poll.options.mapIndexed { index, option ->
        "${index + 1}. $option"
    }).joinToString("\n")
    is ChatPoll.Vote -> "Voted in a room poll."
}

internal data class ChatPollResult(val poll: ChatPoll.Open, val counts: List<Int>, val selection: Int?) {
    fun shareText(): String = (listOf(poll.question) + poll.options.mapIndexed { index, option ->
        "$option: ${counts[index]}"
    } + "Results from the votes loaded in chat.").joinToString("\n")
}

internal fun chatPollResults(messages: List<ChatMessage>, self: String): Map<String, ChatPollResult> {
    val polls = messages.mapNotNull { message ->
        (message.poll as? ChatPoll.Open)?.let { refOf(message).key to it }
    }.toMap()
    val votes = mutableMapOf<String, MutableMap<String, ChatMessage>>()
    for (message in messages) {
        val vote = message.poll as? ChatPoll.Vote ?: continue
        val poll = polls[vote.poll.key] ?: continue
        if (vote.option !in poll.options.indices) continue
        val voters = votes.getOrPut(vote.poll.key) { mutableMapOf() }
        val previous = voters[message.participant]
        if (previous == null || later(message, previous)) voters[message.participant] = message
    }
    return polls.mapValues { (key, poll) ->
        val voters = votes[key].orEmpty()
        val counts = MutableList(poll.options.size) { 0 }
        for (message in voters.values) counts[(message.poll as ChatPoll.Vote).option]++
        ChatPollResult(poll, counts, (voters[self]?.poll as? ChatPoll.Vote)?.option)
    }
}
