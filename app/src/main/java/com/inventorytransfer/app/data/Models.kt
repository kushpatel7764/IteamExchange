package com.inventorytransfer.app.data

import java.math.BigDecimal
import java.math.RoundingMode

data class InventoryItem(
    val upc: String,
    val name: String,
    val cost: BigDecimal?,
)

data class TransferLine(
    val id: Long,
    val barcode: String,
    val name: String,
    val qty: Int,
    /** Null while the cost is not known yet; it can be filled in later. */
    val unitCost: BigDecimal?,
) {
    val lineTotal: BigDecimal? get() = unitCost?.multiply(BigDecimal(qty))?.setScale(2, RoundingMode.HALF_UP)
}

data class TransferSession(
    val fromStore: String,
    val toStore: String,
    val preparedBy: String,
    val startedAt: Long,
    val lines: List<TransferLine> = emptyList(),
) {
    val totalQty: Int get() = lines.sumOf { it.qty }
    /** Sum of the lines whose cost is known. */
    val totalCost: BigDecimal get() = lines.fold(BigDecimal.ZERO) { acc, l -> acc + (l.lineTotal ?: BigDecimal.ZERO) }
    val missingCostCount: Int get() = lines.count { it.unitCost == null }
}

/** A submitted transfer, kept so missing costs can be filled in and the invoice rebuilt later. */
data class SubmittedTransfer(
    val invoiceNumber: String,
    val pdfFileName: String,
    val createdAt: Long,
    val updatedAt: Long?,
    val session: TransferSession,
)

/** Parses user/spreadsheet money text like "$1,234.50" into a BigDecimal. */
fun parseMoney(text: String): BigDecimal? {
    val cleaned = text.trim().replace(Regex("[^0-9.\\-]"), "")
    if (cleaned.isEmpty() || cleaned == "." || cleaned == "-") return null
    return cleaned.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }
}
