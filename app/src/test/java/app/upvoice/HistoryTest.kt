package app.upvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest {
    private val h = History()

    @Test fun untouchedResultGoesBackToSource() {
        assertEquals("исходный", h.source("исходный", false))
        h.processed("исходный", "коротко", false)
        assertEquals("исходный", h.source("коротко", false))
        assertEquals("исходный", h.source("коротко \n", false))
        h.processed("коротко", "деловой", false)
        assertEquals("исходный", h.source("деловой", false))
    }

    @Test fun editedResultIsNewSource() {
        h.processed("исходный", "коротко", false)
        assertEquals("коротко и ещё", h.source("коротко и ещё", false))
        h.processed("коротко и ещё", "деловой", false)
        assertEquals("коротко и ещё", h.source("деловой", false))
        assertEquals("коротко и ещё", h.undo("деловой"))
        assertEquals("коротко", h.undo("коротко и ещё"))
        assertEquals("исходный", h.source("коротко", false))
        assertEquals("исходный", h.undo("коротко"))
        assertFalse(h.canUndo("исходный"))
    }

    @Test fun undoAllAndRedoAll() {
        assertFalse(h.canUndo("а")); assertFalse(h.canRedo("а"))
        h.processed("а", "б", false); h.processed("б", "в", false); h.processed("в", "г", false)
        assertFalse(h.canRedo("г"))
        assertEquals("в", h.undo("г")); assertEquals("б", h.undo("в")); assertEquals("а", h.undo("б"))
        assertFalse(h.canUndo("а")); assertTrue(h.canRedo("а"))
        assertEquals("а", h.undo("а"))
        assertEquals("б", h.redo("а")); assertEquals("в", h.redo("б")); assertEquals("г", h.redo("в")); assertEquals("г", h.redo("г"))
        assertFalse(h.canRedo("г"))
    }

    @Test fun undoKeepsEdits() {
        h.processed("а", "б", false)
        assertEquals("б", h.undo("б плюс"))
        assertTrue(h.canRedo("б"))
        assertEquals("б плюс", h.redo("б"))
    }

    @Test fun editAfterUndoDropsRedo() {
        h.processed("а", "б", false); h.undo("б")
        assertFalse(h.canRedo("а плюс")); assertTrue(h.canUndo("а плюс"))
        h.processed("а плюс", "в", false)
        assertFalse(h.canRedo("в"))
        assertEquals("а плюс", h.undo("в")); assertEquals("а", h.undo("а плюс")); assertFalse(h.canUndo("а"))
    }

    @Test fun erasedTextComesBack() {
        h.processed("а", "б", false)
        assertEquals("б", h.undo("")); assertEquals("а", h.undo("б"))
    }

    @Test fun sameResultAddsNothing() {
        h.processed("а", "а", false)
        assertFalse(h.canUndo("а"))
        h.processed("а", "б", false); h.processed("б", "б", false)
        assertEquals("а", h.undo("б")); assertFalse(h.canUndo("а"))
    }

    @Test fun translationTakesProcessedText() {
        assertEquals("а", h.source("а", true))
        h.processed("а", "коротко", false)
        assertEquals("коротко", h.source("коротко", true))
        h.processed("коротко", "short", true)
        assertEquals("ещё один перевод берёт не английский", "коротко", h.source("short", true))
        assertEquals("новый стиль снова из исходного", "а", h.source("short", false))
        h.processed("short", "kurz", true)
        assertEquals("коротко", h.source("kurz", true))
        assertEquals("short", h.undo("kurz")); assertEquals("коротко", h.undo("short")); assertEquals("а", h.undo("коротко"))
    }
}
