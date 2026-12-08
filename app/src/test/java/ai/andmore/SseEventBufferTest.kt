package ai.andmore

import ai.andmore.agent.ServiceError
import ai.andmore.agent.SseEventBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SseEventBufferTest {
    @Test fun keepsMultilineEventsAndDispatchesAnEmptyDataField() {
        val events = mutableListOf<String>()
        val buffer = SseEventBuffer(5) { events += it }
        listOf("id: 9", ": heartbeat", "data:  a", "data:", "data:bc", "", "data:").forEach(buffer::accept)
        buffer.flush()
        buffer.flush()
        assertEquals(listOf("a\n\nbc", ""), events)
    }

    @Test fun emptyDataLinesConsumeTheirSeparatorAndAreBounded() {
        val events = mutableListOf<String>()
        val buffer = SseEventBuffer(2) { events += it }
        repeat(3) { buffer.accept("data:") }
        assertThrows(ServiceError::class.java) { buffer.accept("data:") }
        assertEquals(emptyList<String>(), events)
    }

    @Test fun accountingResetsBetweenEvents() {
        val events = mutableListOf<String>()
        val buffer = SseEventBuffer(3) { events += it }
        listOf("data:abc", "", "data:def", "").forEach(buffer::accept)
        assertEquals(listOf("abc", "def"), events)
    }
}
