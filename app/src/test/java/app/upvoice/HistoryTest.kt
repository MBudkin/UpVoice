package app.upvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryTest {
    private val h = History()

    @Test fun untouchedResultGoesBackToSource() {
        assertEquals("исходный", h.source("исходный"))
        h.processed("исходный", "коротко")
        assertEquals("исходный", h.source("коротко"))
        assertEquals("исходный", h.source("коротко \n"))
        h.processed("коротко", "деловой")
        assertEquals("исходный", h.source("деловой"))
    }

    @Test fun editedResultIsNewSource() {
        h.processed("исходный", "коротко")
        assertEquals("коротко и ещё", h.source("коротко и ещё"))
        h.processed("коротко и ещё", "деловой")
        assertEquals("коротко и ещё", h.source("деловой"))
        assertEquals("коротко и ещё", h.undo("деловой"))
        assertEquals("коротко", h.undo("коротко и ещё"))
        assertEquals("исходный", h.source("коротко"))
        assertEquals("исходный", h.undo("коротко"))
        assertFalse(h.canUndo("исходный"))
    }

    @Test fun undoAllAndRedoAll() {
        assertFalse(h.canUndo("а")); assertFalse(h.canRedo("а"))
        h.processed("а", "б"); h.processed("б", "в"); h.processed("в", "г")
        assertFalse(h.canRedo("г"))
        assertEquals("в", h.undo("г")); assertEquals("б", h.undo("в")); assertEquals("а", h.undo("б"))
        assertFalse(h.canUndo("а")); assertTrue(h.canRedo("а"))
        assertEquals("а", h.undo("а"))
        assertEquals("б", h.redo("а")); assertEquals("в", h.redo("б")); assertEquals("г", h.redo("в")); assertEquals("г", h.redo("г"))
        assertFalse(h.canRedo("г"))
    }

    @Test fun undoKeepsEdits() {
        h.processed("а", "б")
        assertEquals("б", h.undo("б плюс"))
        assertTrue(h.canRedo("б"))
        assertEquals("б плюс", h.redo("б"))
    }

    @Test fun editAfterUndoDropsRedo() {
        h.processed("а", "б"); h.undo("б")
        assertFalse(h.canRedo("а плюс")); assertTrue(h.canUndo("а плюс"))
        h.processed("а плюс", "в")
        assertFalse(h.canRedo("в"))
        assertEquals("а плюс", h.undo("в")); assertEquals("а", h.undo("а плюс")); assertFalse(h.canUndo("а"))
    }

    @Test fun erasedTextComesBack() {
        h.processed("а", "б")
        assertEquals("б", h.undo("")); assertEquals("а", h.undo("б"))
    }

    @Test fun sameResultAddsNothing() {
        h.processed("а", "а")
        assertFalse(h.canUndo("а"))
        h.processed("а", "б"); h.processed("б", "б")
        assertEquals("а", h.undo("б")); assertFalse(h.canUndo("а"))
    }
}
