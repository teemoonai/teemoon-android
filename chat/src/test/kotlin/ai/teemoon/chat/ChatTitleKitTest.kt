// ports: teemoonTests/ConformanceChatTitleVectors.swift (iOS v1.3.0)
//
// conformance/vendor/chattitles.json (kit 0.2.1, byte for byte iOS's, sha256 84a8b041…ff03): the chat-title rules
// (docs/CHAT_TITLES.md) — the request's prompt, the reply's sanitiser, when a request is sent, what a returned title may
// overwrite. Every case runs through the plain rule objects in ChatTitle.kt. Rules only: no request is sent yet.
package ai.teemoon.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTitleKitTest {
    private val doc = Json.parseToJsonElement(javaClass.getResourceAsStream("/chattitles.json")!!.reader().readText()).jsonObject
    private val v = doc["vectors"]!!.jsonObject
    private val prompt = v["prompt"]!!.jsonObject
    private val examples = prompt["examples"]!!.jsonArray.map { it.jsonObject }
    private val sanitise = v["sanitise"]!!.jsonArray.map { it.jsonObject }
    private val trigger = v["trigger"]!!.jsonArray.map { it.jsonObject }
    private val write = v["write"]!!.jsonArray.map { it.jsonObject }

    private fun JsonElement?.str(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content
    private fun source(raw: String?) = ChatTitleSource.entries.firstOrNull { it.raw == raw }

    @Test fun theKitIsChattitles021WithItsCases() {
        assertEquals("chattitles", doc["fixtureClass"].str())
        assertEquals("0.2.1", doc["kitVersion"].str())
        assertEquals(4, examples.size); assertEquals(28, sanitise.size); assertEquals(21, trigger.size); assertEquals(7, write.size)
    }

    @Test fun thePromptsConstantsAreTheKits() {
        assertEquals(prompt["system"].str(), ChatTitlePrompt.system)
        assertEquals(prompt["maxTokens"]!!.jsonPrimitive.int, ChatTitlePrompt.maxTokens)
        assertEquals(prompt["cut"]!!.jsonPrimitive.int, ChatTitlePrompt.cut)
        assertEquals(prompt["separator"].str(), ChatTitlePrompt.separator)
        assertEquals(prompt["imageOnly"].str(), ChatTitlePrompt.imageOnly)
    }

    @Test fun thePromptIsShapedAsTheRuleSays() {
        val red = examples.filter { ChatTitlePrompt.user(it["firstUserText"].str()!!, it["firstReply"].str()!!) != it["user"].str() }
        assertTrue("red prompt cases: " + red.joinToString { it["name"].str()!! }, red.isEmpty())
    }

    @Test fun everyReplySanitisesAsTheRuleSays() {
        val red = sanitise.filter { ChatTitleSanitiser.title(it["reply"].str()!!) != it["title"].str() }
        assertTrue("red sanitise cases: " + red.joinToString { "${it["name"].str()} -> '${ChatTitleSanitiser.title(it["reply"].str()!!)}' want '${it["title"].str()}'" }, red.isEmpty())
    }

    @Test fun everyTriggerCaseDecidesAsTheRuleSays() {
        val red = trigger.filter {
            val s = ChatTitleTrigger.State(
                turnEnd = ChatTitleTrigger.TurnEnd.valueOf(it["turnEnd"].str()!!.uppercase()),
                completedReplies = it["completedReplies"]!!.jsonPrimitive.int,
                storedTitle = it["storedTitle"].str(), source = source(it["source"].str()),
                settingOn = it["settingOn"]!!.jsonPrimitive.boolean, sendClear = it["sendClear"]!!.jsonPrimitive.boolean,
                triedThisLaunch = it["triedThisLaunch"]!!.jsonPrimitive.boolean, owed = it["owed"]!!.jsonPrimitive.boolean)
            ChatTitleTrigger.shouldRequest(s) != it["request"]!!.jsonPrimitive.boolean || ChatTitleTrigger.owesTitle(s) != it["owe"]!!.jsonPrimitive.boolean
        }
        assertTrue("red trigger cases: " + red.joinToString { it["name"].str()!! }, red.isEmpty())
    }

    @Test fun everyWriteCaseStoresAsTheRuleSays() {
        val red = write.filter {
            val r = ChatTitleWrite.apply(it["generated"].str()!!, it["storedTitle"].str(), source(it["source"].str()))
            r?.title != it["resultTitle"].str() || r?.source?.raw != it["resultSource"].str()
        }
        assertTrue("red write cases: " + red.joinToString { it["name"].str()!! }, red.isEmpty())
    }
}
