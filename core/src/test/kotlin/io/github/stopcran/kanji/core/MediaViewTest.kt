package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.MediaView
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class MediaViewTest {
    private class CountingSource(val backing: MutableMap<String, ByteArray>) : AbstractMap<String, ByteArray>() {
        var reads = 0
        override val entries get() = backing.entries
        override fun get(key: String): ByteArray? = backing[key].also { reads++ }
    }

    @Test
    fun viewsReadLazilyAndRecheckEveryRead() {
        val a = "a".toByteArray()
        val source = CountingSource(mutableMapOf("images/a.webp" to a, "images/b.webp" to "b".toByteArray()))
        val builder = MediaView.Builder(source)
        builder.put("images/a.webp", "images/a.webp", ContentParser.rawSha256(a))
        builder.put("hash-b", "images/b.webp", ContentParser.rawSha256("b".toByteArray()))
        val view = builder.build()
        val narrowed = view.only(setOf("images/a.webp"))
        assertEquals(0, source.reads)
        assertEquals(setOf("images/a.webp"), narrowed.keys)
        assertArrayEquals(a, narrowed["images/a.webp"])
        assertEquals(1, source.reads)

        source.backing["images/b.webp"] = "changed".toByteArray()
        assertThrows(IOException::class.java) { view["hash-b"] }
        source.backing.remove("images/a.webp")
        assertThrows(IOException::class.java) { view.values.first() }
    }
}
