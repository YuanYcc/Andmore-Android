package ai.andmore

import ai.andmore.agent.ServiceError
import ai.andmore.device.SharedFiles
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedFilesTest {
    @get:Rule val folder = TemporaryFolder()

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
}
