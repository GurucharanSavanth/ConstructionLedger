package com.constructioncost.nativeapp.platform.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewChunksTest {
    @Test fun splitsLinesAndBoundsLongLinesWithoutLosingText() {
        val long = "x".repeat(10_000)
        val text = "a,b\n\n$long\nend"
        val chunks = previewChunks(text)
        assertTrue(chunks.all { it.length <= 4096 })
        assertEquals(listOf("a,b", ""), chunks.take(2))
        assertEquals("end", chunks.last())
        assertEquals(text.replace("\n", ""), chunks.joinToString(""))
        assertEquals(6, chunks.size)
    }

    @Test fun denseNewlinesStayBoundedAndSayThePreviewStopped() {
        val chunks = previewChunks("\n".repeat(1_048_576))
        assertEquals(PREVIEW_CHUNK_LIMIT + 1, chunks.size)
        assertTrue(chunks.last().startsWith("Preview limited to the first 20,000 lines"))
        assertEquals(List(PREVIEW_CHUNK_LIMIT) { "row" }, previewChunks(List(PREVIEW_CHUNK_LIMIT) { "row" }.joinToString("\n")))
    }

    @Test fun neverSplitsASurrogatePair() {
        val line = "x".repeat(4095) + "😀" + "y"
        val chunks = previewChunks(line)
        assertEquals(listOf("x".repeat(4095), "😀y"), chunks)
        assertTrue(chunks.none { it.isNotEmpty() && Character.isHighSurrogate(it.last()) })
    }

    @Test fun theReaderCapNeverKeepsHalfASurrogatePair() {
        val file = java.io.File.createTempFile("preview", ".txt")
        try {
            val kept = "x".repeat(1_048_575)
            file.writeText(kept + "😀")
            assertTrue(previewText(file).startsWith(kept + "\n\nPreview limited"))
        } finally { file.delete() }
    }
}
