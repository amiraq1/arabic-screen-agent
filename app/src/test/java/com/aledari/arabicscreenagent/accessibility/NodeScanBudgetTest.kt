package com.aledari.arabicscreenagent.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeScanBudgetTest {

    @Test
    fun `reaching the 1000 node limit rejects the next node and marks scan incomplete`() {
        val budget = NodeScanBudget(
            maxNodes = NodeTreeExtractor.MAX_SECURITY_SCAN_NODES,
            maxDepth = 28
        )

        repeat(NodeTreeExtractor.MAX_SECURITY_SCAN_NODES) {
            assertTrue(budget.reserveNode(depth = 0))
        }

        assertEquals(NodeTreeExtractor.MAX_SECURITY_SCAN_NODES, budget.scannedNodes)
        assertFalse(budget.reserveNode(depth = 0))
        assertFalse(budget.isComplete)
    }
}
