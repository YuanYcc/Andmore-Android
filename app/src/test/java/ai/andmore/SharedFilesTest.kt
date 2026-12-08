package ai.andmore

import ai.andmore.agent.ServiceError
import ai.andmore.device.SharedFiles
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun readsLargeUtf8FileAcrossPageBoundaries() {
        val limit = 1024 * 1024
        val content = "a".repeat(limit - 1) + "中文🙂".repeat(16_000) + "结束"
        folder.newFile("large.txt").writeText(content)
        val files = SharedFiles(folder.root)
        var offset = 0
        var pages = 0
        val reconstructed = StringBuilder()
        do {
            val page = files.readText("large.txt", offset, maxBytes = limit)
            assertEquals(offset, page.offset)
            reconstructed.append(page.contents)
            pages++
            offset = page.nextOffset ?: break
        } while (pages < 10)
        assertEquals(2, pages)
        assertEquals(content, reconstructed.toString())
        val whole = files.readText("large.txt")
        assertNull(whole.nextOffset)
        assertEquals(content, whole.contents)
    }

    @Test
    fun writesUtf8ThenListsAndMovesWithoutOverwriting() {
        val fileManager = SharedFiles(folder.root)
        val first = fileManager.createText("测试", "第一行")
        val second = fileManager.createText("测试.txt", "第二行")
        assertEquals("Download/测试.txt", first)
        assertEquals("Download/测试 (1).txt", second)
        assertEquals("第一行", fileManager.readText(first).contents)
        assertEquals(2, fileManager.list("Download", "测试").entries.size)
        assertThrows(ServiceError::class.java) { fileManager.move(second, first) }
        assertEquals("第一行", fileManager.readText(first).contents)
        val target = fileManager.move(second, "Download/完成.txt")
        assertEquals("第二行", fileManager.readText(target).contents)
    }

    @Test
    fun rejectsPathsOutsideSharedStorageAndOtherAppsPrivateData() {
        val fileManager = SharedFiles(folder.root)
        assertThrows(ServiceError::class.java) { fileManager.readText("../outside.txt") }
        assertThrows(ServiceError::class.java) { fileManager.createText("Android/data/私有.txt", "测试") }
        assertThrows(ServiceError::class.java) { fileManager.list("/proc", "") }
    }

    @Test
    fun defaultSearchStaysInCommonFolders() {
        val files = SharedFiles(folder.root)
        folder.newFolder("Download")
        folder.newFolder("Other")
        folder.newFile("Download/测试.txt")
        folder.newFile("Other/测试.txt")
        assertEquals(listOf("Download/测试.txt"), files.search("测试", "").matches.map { it.path })
        assertEquals(listOf("Download"), files.search("测试", "").searched)
        assertEquals(listOf("Download"), files.search("测试", "/sdcard/.", allowRootSearch = false).searched)
        assertEquals(listOf("Other/测试.txt"), files.search("测试", "Other").matches.map { it.path })
    }

    @Test
    fun searchesNestedFilesAndReturnsExactPathsWithoutFollowingLinks() {
        val files = SharedFiles(folder.root)
        folder.newFolder("Download", "archive")
        folder.newFolder("Android", "media", "example.app")
        folder.newFolder("Android", "data", "example.app")
        folder.newFile("Download/archive/测试.txt")
        folder.newFile("Android/data/example.app/测试.txt")
        val shortcut = folder.root.toPath().resolve("shortcut")
        java.nio.file.Files.createSymbolicLink(shortcut, java.nio.file.Path.of("Android/data/example.app"))
        val found = files.search("测试", "/")
        assertFalse(found.limited)
        assertEquals(listOf("Download/archive/测试.txt"), found.matches.map { it.path })
        assertEquals("Android/media/example.app", files.locate("/sdcard/Android/media/example.app").path)
        assertThrows(ServiceError::class.java) { files.locate("shortcut/测试.txt") }
    }
}
