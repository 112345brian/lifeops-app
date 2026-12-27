package com.lifeops.desktop

import com.lifeops.briefing.attach.Attachment
import com.lifeops.briefing.attach.FileRemote
import com.lifeops.briefing.attach.Kind
import com.lifeops.briefing.attach.sha256Hex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AttachmentStoreTest {
    private val dir = kotlin.io.path.createTempDirectory("attachments").toFile()
    private var now = 1_000L
    private val store = AttachmentStore(dir) { now }

    private class Cloud : FileRemote {
        val files = mutableMapOf<String, ByteArray>()
        override fun putFile(id: String, bytes: ByteArray) { files[id] = bytes }
        override fun getFile(id: String, chunks: Int): ByteArray? = files[id]
        override fun deleteFile(id: String, chunks: Int) { files.remove(id) }
        override fun note(note: Attachment) = Unit
    }

    private fun sent(bytes: ByteArray, sha: String = sha256Hex(bytes)) =
        Attachment("0123456789abcdef", "t1", now, Kind.FILE, "a.pdf", size = bytes.size.toLong(), chunks = 1, sha = sha)

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `a task id never becomes a path, and a Word file is kept as its text`() {
        val docx = File(dir, "brief.docx")
        ZipOutputStream(docx.outputStream()).use {
            it.putNextEntry(ZipEntry("word/document.xml"))
            it.write("<w:p><w:t>Read &amp; answer</w:t></w:p><w:p><w:t>Twice</w:t></w:p>".toByteArray())
        }
        store.addFile("..\\..\\evil", docx)
        val (att, file) = store.localFiles("..\\..\\evil").single()
        assertEquals("brief.docx", att.name)
        assertEquals("txt", file.extension)
        assertEquals("Read & answer\nTwice\n", file.readText())
        assertEquals("attachments", file.parentFile.parentFile.name)
        assertTrue(runCatching { store.addFile("t1", File(dir, "a.exe").apply { writeText("x") }) }.isFailure)
    }

    @Test
    fun `chunks are deleted only after the file is here, and a wrong one is dropped`() {
        val cloud = Cloud()
        val bytes = "pdf".toByteArray()
        cloud.files["0123456789abcdef"] = bytes
        store.receive(listOf(sent(bytes, "0".repeat(64))))
        assertTrue(store.pull(cloud))
        assertTrue(store.list("t1").isEmpty())
        assertTrue(cloud.files.isEmpty())
        // The same line again does not bring it back.
        assertFalse(store.receive(listOf(sent(bytes))))
    }

    @Test
    fun `a file removed before it arrived still leaves no chunks behind`() {
        val cloud = Cloud()
        val bytes = "pdf".toByteArray()
        cloud.files["0123456789abcdef"] = bytes
        store.receive(listOf(sent(bytes), Attachment("fedcba9876543210", "t1", 2, Kind.REMOVE, ref = "0123456789abcdef")))
        assertTrue(store.list("t1").isEmpty())
        store.pull(cloud)
        assertTrue(cloud.files.isEmpty())
    }

    @Test
    fun `attachments of a task that is gone are deleted after a week`() {
        store.addFile("t1", File(dir, "a.txt").apply { writeText("x") })
        val file = store.localFiles("t1").single().second
        store.prune(emptySet())
        assertTrue(file.exists())
        now += 8 * 24 * 60 * 60_000L
        store.prune(emptySet())
        assertFalse(file.exists())
    }
}
