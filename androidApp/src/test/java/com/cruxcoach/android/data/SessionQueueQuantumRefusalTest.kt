package com.cruxcoach.android.data

import com.cruxcoach.android.ble.QueueItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionQueueQuantumRefusalTest {
    private fun item(uuid: String, angle: Int = 30) = QueueItem(climbUuid = uuid, angle = angle)

    @Test
    fun `the refusal shows only for the climb and angle it was made for`() {
        val refusal = QuantumPlaylistRefusal(climbUuid = "a", angle = 30, message = 42)
        val queue = listOf(item("a"), item("b"))

        assertEquals(42, SessionQueueState(queue = queue, currentIndex = 0, quantumRefusal = refusal).currentClimbQuantumRefusal)
        assertNull(SessionQueueState(queue = queue, currentIndex = 1, quantumRefusal = refusal).currentClimbQuantumRefusal)
        assertNull(
            SessionQueueState(queue = listOf(item("a", angle = 40)), currentIndex = 0, quantumRefusal = refusal)
                .currentClimbQuantumRefusal,
        )
        assertNull(SessionQueueState(queue = queue, currentIndex = 0).currentClimbQuantumRefusal)
    }
}
