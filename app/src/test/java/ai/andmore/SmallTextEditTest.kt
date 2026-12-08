package ai.andmore

import ai.andmore.agent.ServiceError
import ai.andmore.device.SmallTextEdit
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmallTextEditTest {
    @get:Rule val temp = TemporaryFolder()
    private fun sample(text: String, name: String = "tiny.py"): File =
        File(temp.root, "Documents/$name").apply { parentFile.mkdirs(); writeText(text) }

    @Test fun previewDoesNotWriteAndApplyPreservesUntouchedBytes() {
        val file = sample("\uFEFFdef calc():\r\n    return 1\r\n# untouched\r\n")
        val edit = SmallTextEdit(temp.root)
        val plan = edit.plan("Documents/tiny.py", "return 1", "return 2")
        assertTrue(plan.preview.contains("return 2"))
        assertTrue(file.readText().contains("return 1"))
        assertTrue(edit.apply(plan).matches(Regex("[0-9a-f]{64}")))
        assertEquals("\uFEFFdef calc():\r\n    return 2\r\n# untouched\r\n", file.readText())
    }

    @Test fun staleApprovalAndAmbiguousMatchesCannotOverwrite() {
        val file = sample("a a")
        val edit = SmallTextEdit(temp.root)
        assertThrows(ServiceError::class.java) { edit.plan("Documents/tiny.py", "a", "b") }
        val plan = edit.plan("Documents/tiny.py", "a a", "b")
        file.writeText("newer contents")
        assertThrows(ServiceError::class.java) { edit.apply(plan) }
        assertEquals("newer contents", file.readText())
    }

    @Test fun traversalPrivateFilesAndSymlinksAreRejected() {
        val file = sample("a")
        val outside = File(temp.root, "outside.py").apply { writeText("a") }
        Files.createSymbolicLink(File(file.parentFile, "shortcut.py").toPath(), outside.toPath())
        val edit = SmallTextEdit(temp.root)
        for (path in listOf("Documents/../outside.py", "Android/data/example.txt", "Documents/shortcut.py"))
            assertThrows(ServiceError::class.java) { edit.plan(path, "a", "b") }
        assertEquals("a", outside.readText())
    }

    @Test fun binaryOrInvalidUtf8IsRejected() {
        val file = sample("a")
        val edit = SmallTextEdit(temp.root)
        file.writeBytes(byteArrayOf(97, 0, 98))
        assertThrows(ServiceError::class.java) { edit.plan("Documents/tiny.py", "a", "b") }
        file.writeBytes(byteArrayOf(97, -1))
        assertThrows(ServiceError::class.java) { edit.plan("Documents/tiny.py", "a", "b") }
    }
}
