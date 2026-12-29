package app.upvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextTest {
    @Test fun emptyField() = assertEquals("Привет.", fitAfter("", "Привет."))
    @Test fun unknownContext() = assertEquals("Привет.", fitAfter(null, "Привет."))
    @Test fun newSentence() = assertEquals(" Как дела?", fitAfter("Привет.", "Как дела?"))
    @Test fun continuesSentence() = assertEquals(" и потом домой.", fitAfter("Зайду в магазин", "И потом домой."))
    @Test fun afterComma() = assertEquals("как дела?", fitAfter("Привет, ", "Как дела?"))
    @Test fun abbreviationStays() = assertEquals(" США.", fitAfter("Лечу в", "США."))
    @Test fun englishIStays() = assertEquals(" I'm here", fitAfter("and", "I'm here"))
    @Test fun newLine() = assertEquals("Второй абзац.", fitAfter("Первый\n", "Второй абзац."))
    @Test fun insideBracket() = assertEquals("Пример", fitAfter("Текст (", "Пример"))
    @Test fun cutOff() = assertEquals("Я говорю медленно", finalText(" Я говорю медленно... "))
    @Test fun question() = assertEquals("Правда?", finalText("Правда?"))

    @Test fun middleOfSentence() = assertEquals(" завтра утром", fitBetween("Приеду", "Завтра утром.", " и позвоню"))
    @Test fun beforeWord() = assertEquals("Привет. ", fitBetween("", "Привет.", "Как дела?"))
    @Test fun beforeComma() = assertEquals(" друг", fitBetween("Привет", "Друг.", ", как дела?"))
    @Test fun atTheEnd() = assertEquals(" Пока.", fitBetween("Привет.", "Пока.", ""))
    @Test fun nothingSaid() = assertEquals("", fitBetween("Привет.", "", "Как дела?"))

    @Test fun words() {
        assertEquals(4 until 7, wordAt("Это раз, два", 5)); assertEquals(4 until 7, wordAt("Это раз, два", 7))
        assertEquals(0 until 3, wordAt("Это", 0)); assertTrue(wordAt("а  б", 2).isEmpty()); assertTrue(wordAt("", 0).isEmpty())
    }

    @Test fun editsAroundSpeech() {
        val r = LiveRegion(10, 20)
        assertTrue(r.shift(20, 0, 5)); assertEquals(10 to 20, r.start to r.end)
        assertTrue(r.shift(2, 3, 1)); assertEquals(8 to 18, r.start to r.end)
        assertFalse(r.shift(7, 3, 0))
    }

    @Test fun minimalChange() {
        fun apply(a: String, b: String): String {
            val d = difference(a, b) ?: return a
            return a.substring(0, d.first) + b.substring(d.first, b.length - (a.length - d.last - 1)) + a.substring(d.last + 1)
        }
        assertNull(difference("одно", "одно"))
        for ((a, b) in listOf("" to "да", "да" to "", "аа" to "ааа", "ааа" to "аа", "я иду" to "я не иду", "ок 😀" to "ок 😁", "😀ок" to "😁ок"))
            assertEquals(b, apply(a, b))
        assertEquals(5 until 5, difference("Приве", "Привет"))
    }
}
