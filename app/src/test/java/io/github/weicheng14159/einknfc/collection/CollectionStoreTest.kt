package io.github.weicheng14159.einknfc.collection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CollectionStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val store by lazy { CollectionStore(tmp.root) }
    private fun add(c: String, name: String, data: String = name) = store.add(c, name, data.byteInputStream())

    @Test
    fun `collections and images are listed in natural order`() {
        add("zen", "p_10.jpg"); add("zen", "p_2.jpg"); add("zen", "notes.txt"); add("art", "a.png")
        val list = store.list()
        assertEquals(listOf("art", "zen"), list.map { it.name })
        assertEquals(listOf("p_2.jpg", "p_10.jpg"), list[1].images.map { it.name })
    }

    @Test
    fun `importing the same file twice keeps one copy, a different file gets a new name`() {
        add("zen", "a.jpg", "same"); add("zen", "a.jpg", "same"); add("zen", "a.jpg", "other")
        assertEquals(setOf("a.jpg", "a-2.jpg"), store.get("zen")!!.images.map { it.name }.toSet())
        assertTrue(tmp.root.resolve("zen").listFiles()!!.none { it.name.endsWith(".part") })
    }

    @Test
    fun `rotation covers enabled collections, or all when none chosen`() {
        add("a", "1.jpg"); add("b", "2.jpg")
        assertEquals(listOf("1.jpg", "2.jpg"), store.rotation(emptySet()).map { it.name })
        assertEquals(listOf("2.jpg"), store.rotation(setOf("b")).map { it.name })
    }

    @Test
    fun `names cannot escape the collection folder`() {
        add("../evil", "../../x.jpg")
        assertTrue(tmp.root.resolve("_evil").isDirectory)
        assertFalse(tmp.root.parentFile!!.resolve("x.jpg").exists())
        assertNull(store.get("../" + tmp.root.name))
        assertFalse(store.delete(".."))
    }

    @Test
    fun `delete removes a collection`() {
        add("a", "1.jpg")
        assertTrue(store.delete("a"))
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `image names and natural order`() {
        assertTrue(CollectionStore.isImageName("A.JPEG"))
        assertFalse(CollectionStore.isImageName("page_010"))
        assertFalse(CollectionStore.isImageName(".hidden.jpg"))
        assertEquals("Photos", CollectionStore.safeName("  ..  "))
        assertEquals(listOf("01_Kidney", "02_Liver", "10_Blood"), listOf("10_Blood", "02_Liver", "01_Kidney").sortedWith(NaturalOrder))
    }

    @Test
    fun `long names are shortened but keep their extension`() {
        val long = "Folder__Sub__" + "x".repeat(120) + ".jpg"
        val stored = add("zen", long)
        assertTrue(stored.name.endsWith(".jpg"))
        assertTrue(stored.name.length <= 80)
        assertEquals(1, store.get("zen")!!.images.size)
    }

    @Test
    fun `re-importing finds identical copies under suffixed names too`() {
        add("zen", "a.jpg", "one"); add("zen", "a.jpg", "two")
        add("zen", "a.jpg", "two"); add("zen", "a.jpg", "one")
        assertEquals(2, store.get("zen")!!.images.size)
    }

    @Test
    fun `stale or unknown chosen names fall back to every collection`() {
        add("a", "1.jpg"); add("b", "2.jpg")
        assertEquals(2, store.rotation(setOf("gone")).size)
        assertEquals(listOf("2.jpg"), store.rotation(setOf("gone", "b")).map { it.name })
    }

    @Test
    fun `delete refuses paths outside the store`() {
        add("a", "1.jpg")
        assertFalse(store.delete(".."))
        assertFalse(store.delete("."))
        assertFalse(store.delete("a/.."))
        assertTrue(tmp.root.resolve("a").isDirectory)
    }
}
