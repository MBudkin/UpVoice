package app.upvoice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AiTest {
    private fun cfg(p: Provider, e: Effort) = AiConfig(p, p.url, "k", "m", e)
    private val style = Style("x", "✨", "Имя", "Задание")

    @Test fun urls() {
        assertEquals("", Ai.normalizeUrl("  "))
        assertEquals("https://my.host/api/v1", Ai.normalizeUrl(" my.host/api/v1/ "))
        assertEquals("http://10.0.0.2:8080", Ai.normalizeUrl("http://10.0.0.2:8080/"))
        assertEquals("https://a.b/v1", Ai.normalizeUrl("https://a.b/v1/chat/completions"))
    }

    @Test fun pathIsGuessedOnlyWhenMissing() {
        assertEquals(listOf("https://a.b/api/v1", "https://a.b/v1", "https://a.b"), Provider.OPENROUTER.bases("https://a.b"))
        assertEquals(listOf("https://a.b/x"), Provider.OPENROUTER.bases("https://a.b/x"))
    }

    @Test fun effort() {
        assertEquals("low", Ai.body(cfg(Provider.OPENROUTER, Effort.LOW), style, "т").getJSONObject("reasoning").getString("effort"))
        assertEquals("low", Ai.body(cfg(Provider.OPENAI, Effort.LOW), style, "т").getString("reasoning_effort"))
        val auto = Ai.body(cfg(Provider.OPENROUTER, Effort.AUTO), style, "т")
        assertFalse(auto.has("reasoning") || auto.has("reasoning_effort"))
        assertEquals(listOf(Effort.AUTO, Effort.LOW, Effort.HIGH), Effort.options("high,low"))
        assertEquals(listOf(Effort.AUTO), Effort.options(""))
        assertEquals(Effort.entries, Effort.options(null))
    }

    @Test fun answer() {
        fun a(s: String) = Ai.answer(JSONObject(s))
        assertEquals("Да", a("""{"choices":[{"message":{"content":"<text>\n Да \n</text>"},"finish_reason":"stop"}]}"""))
        assertEquals("Да", a("""{"error":null,"choices":[{"message":{"content":[{"type":"text","text":"Да"}]}}]}"""))
        for (bad in listOf(
            "{}", """{"choices":[{"message":{"content":null}}]}""",
            """{"choices":[{"message":{"content":"Да"},"finish_reason":"length"}]}""",
            """{"error":{"message":"нет"}}""", """{"choices":[{"error":{"message":"нет"},"message":{"content":"Да"}}]}""",
        )) assertThrows(bad, AiException::class.java) { a(bad) }
    }

    @Test fun models() {
        val l = Ai.parseModels(JSONObject("""{"data":[
            {"id":"b","supported_parameters":["reasoning"],"reasoning":{"mandatory":true,"supported_efforts":["high","low","none"]},"pricing":{"prompt":"0.0000003","completion":"0.0000012"}},
            {"id":"a","supported_parameters":[]},{"id":"a:batch"},{"id":"gpt"},
            {"id":"img","architecture":{"output_modalities":["image"]}},
            {"id":"n","supported_parameters":[],"reasoning":{"supported_efforts":null}}]}"""))
        assertEquals(listOf("a", "b", "gpt", "n"), l.map { it.id })
        assertEquals(listOf("", "high,low", null), l.take(3).map { it.efforts })
        assertTrue(l[3].efforts!!.contains("none"))
        assertEquals("$0.3 за вход, $1.2 за ответ (1 млн токенов)", l[1].about)
    }

    @Test fun stylesRoundTrip() {
        val back = Styles.parse(Styles.format(Styles.standard))
        assertEquals(Styles.standard.map { it.label + it.prompt }, back.map { it.label + it.prompt })
        assertEquals(listOf("english"), back.filter { it.chain }.map { it.id })
        // список, сохранённый до появления настройки
        assertTrue(Styles.parse("""[{"id":"english","emoji":"","name":"","prompt":""}]""").single().chain)
    }
}
