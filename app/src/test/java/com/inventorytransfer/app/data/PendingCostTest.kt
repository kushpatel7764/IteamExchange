package com.inventorytransfer.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

class PendingCostTest {

    private fun line(id: Long, qty: Int, cost: String?) =
        TransferLine(id, "00$id", "Item $id", qty, cost?.let(::BigDecimal))

    @Test fun totalsSkipItemsWithoutCost() {
        val s = TransferSession("A", "B", "", 0, listOf(line(1, 3, "1.10"), line(2, 5, null), line(3, 2, "0.25")))
        assertEquals(BigDecimal("3.80"), s.totalCost)
        assertEquals(1, s.missingCostCount)
        assertEquals(10, s.totalQty)
        assertNull(s.lines[1].lineTotal)
    }

    @Test fun fillingInCostsUpdatesTotals() {
        val s = TransferSession("A", "B", "", 0, listOf(line(1, 3, "1.10"), line(2, 5, null)))
        val filled = s.copy(lines = s.lines.map { if (it.unitCost == null) it.copy(unitCost = BigDecimal("2")) else it })
        assertEquals(0, filled.missingCostCount)
        assertEquals(BigDecimal("13.30"), filled.totalCost)
    }

    @Test fun blankCostIsNotAPrice() {
        assertNull(parseMoney(""))
        assertNull(parseMoney("   "))
        assertEquals(BigDecimal("1234.50"), parseMoney("$1,234.50"))
    }
}
