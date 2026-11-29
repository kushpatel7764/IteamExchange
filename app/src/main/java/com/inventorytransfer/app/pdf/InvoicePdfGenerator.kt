package com.inventorytransfer.app.pdf

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.inventorytransfer.app.data.TransferSession
import java.io.File
import java.math.BigDecimal
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Draws a transfer invoice on US Letter pages using Android's built-in PdfDocument. */
object InvoicePdfGenerator {

    private const val PAGE_W = 612
    private const val PAGE_H = 792
    private const val MARGIN = 40f
    private const val ROW_LINE_H = 13f

    // Table column left edges and widths (sum = 532 = page width minus margins).
    private val colX = floatArrayOf(40f, 62f, 222f, 368f, 402f, 482f)
    private val colW = floatArrayOf(22f, 160f, 146f, 34f, 80f, 90f)
    private val headers = listOf("#", "Item", "Barcode", "Qty", "Unit Cost", "Total")

    // Barcode drawing: height of the bars, quiet zone (in modules) and module width limits (points).
    private const val BAR_H = 26f
    private const val QUIET_MODULES = 10
    private const val MAX_MODULE_W = 1.3f
    private const val MIN_MODULE_W = 0.7f
    private const val BARCODE_ROW_H = 44f
    private val rightAligned = setOf(3, 4, 5)

    private val money: NumberFormat = NumberFormat.getCurrencyInstance(Locale.US)

    fun fmt(v: BigDecimal): String = money.format(v)

    /**
     * @param createdAt when the transfer was first submitted (kept when the invoice is rebuilt)
     * @param updatedAt set when the invoice is rebuilt after costs were filled in
     */
    fun generate(
        session: TransferSession,
        invoiceNumber: String,
        outFile: File,
        createdAt: Long = System.currentTimeMillis(),
        updatedAt: Long? = null,
    ): File {
        val doc = PdfDocument()
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 18f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9f; color = Color.DKGRAY }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f }
        val bold = Paint(body).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val headerText = Paint(bold).apply { color = Color.WHITE; textSize = 9.5f }
        val fill = Paint().apply { color = Color.rgb(21, 101, 192) }
        val zebra = Paint().apply { color = Color.rgb(242, 245, 250) }
        val line = Paint().apply { color = Color.LTGRAY; strokeWidth = 0.7f }
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 7.5f; typeface = Typeface.MONOSPACE }
        val pending = Paint(bold).apply { color = Color.rgb(198, 40, 40) }

        val dateFormat = SimpleDateFormat("MMM d, yyyy  h:mm a", Locale.US)
        val dateText = dateFormat.format(Date(createdAt))
        val updatedText = updatedAt?.let { "Updated: " + dateFormat.format(Date(it)) }
        val missing = session.missingCostCount

        var pageNo = 0
        var page: PdfDocument.Page? = null
        lateinit var canvas: Canvas
        var y = 0f

        fun drawTableHeader() {
            canvas.drawRect(MARGIN, y, PAGE_W - MARGIN, y + 18f, fill)
            headers.forEachIndexed { i, h -> drawCell(canvas, h, i, y + 12.5f, headerText) }
            y += 22f
        }

        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
            canvas = page!!.canvas
            y = MARGIN
            if (pageNo == 1) {
                canvas.drawText("INVENTORY TRANSFER INVOICE", MARGIN, y + 16f, title)
                canvas.drawText("Invoice #: $invoiceNumber", PAGE_W - MARGIN - bold.measureText("Invoice #: $invoiceNumber"), y + 6f, bold)
                canvas.drawText(dateText, PAGE_W - MARGIN - body.measureText(dateText), y + 20f, body)
                updatedText?.let { canvas.drawText(it, PAGE_W - MARGIN - label.measureText(it), y + 32f, label) }
                if (missing > 0) {
                    canvas.drawText("COSTS PENDING: $missing item(s) without a unit cost", MARGIN, y + 32f, pending)
                }
                y += if (missing > 0 || updatedText != null) 52f else 40f

                val half = (PAGE_W - 2 * MARGIN) / 2
                canvas.drawText("TRANSFER FROM", MARGIN, y, label)
                canvas.drawText("TRANSFER TO", MARGIN + half, y, label)
                y += 14f
                canvas.drawText(session.fromStore.ifBlank { "-" }, MARGIN, y, bold)
                canvas.drawText(session.toStore.ifBlank { "-" }, MARGIN + half, y, bold)
                y += 16f
                if (session.preparedBy.isNotBlank()) {
                    canvas.drawText("Prepared by: ${session.preparedBy}", MARGIN, y, body)
                    y += 16f
                }
                y += 8f
            } else {
                canvas.drawText("Invoice #: $invoiceNumber (continued)", MARGIN, y + 10f, bold)
                y += 24f
            }
            val footer = "Page $pageNo"
            canvas.drawText(footer, PAGE_W - MARGIN - label.measureText(footer), PAGE_H - 20f, label)
            drawTableHeader()
        }

        newPage()

        session.lines.forEachIndexed { index, l ->
            val nameLines = wrap(l.name.ifBlank { "(unnamed item)" }, colW[1] - 6f, body).take(3)
            val bars = InvoiceBarcode.modules(l.barcode)
            val rowH = maxOf(nameLines.size * ROW_LINE_H + 6f, if (bars != null) BARCODE_ROW_H else 0f)
            if (y + rowH > PAGE_H - 60f) newPage()

            if (index % 2 == 1) canvas.drawRect(MARGIN, y - 2f, PAGE_W - MARGIN, y + rowH - 2f, zebra)
            val baseline = y + 9f
            drawCell(canvas, "${index + 1}", 0, baseline, body)
            nameLines.forEachIndexed { i, t -> drawCell(canvas, t, 1, baseline + i * ROW_LINE_H, body) }
            if (bars == null || !drawBarcode(canvas, bars, l.barcode, y, small)) drawCell(canvas, l.barcode, 2, baseline, body)
            drawCell(canvas, l.qty.toString(), 3, baseline, body)
            if (l.unitCost == null) {
                drawCell(canvas, "PENDING", 4, baseline, pending)
                drawCell(canvas, "PENDING", 5, baseline, pending)
            } else {
                drawCell(canvas, fmt(l.unitCost), 4, baseline, body)
                drawCell(canvas, fmt(l.lineTotal!!), 5, baseline, body)
            }
            y += rowH
            canvas.drawLine(MARGIN, y - 2f, PAGE_W - MARGIN, y - 2f, line)
        }

        // Totals + signatures need ~150pt.
        if (y + 150f > PAGE_H - 40f) newPage()
        y += 12f
        val totalsX = colX[3]
        canvas.drawText("Line items:", totalsX, y, body)
        drawRight(canvas, session.lines.size.toString(), y, body)
        y += 16f
        canvas.drawText("Total quantity:", totalsX, y, body)
        drawRight(canvas, session.totalQty.toString(), y, body)
        y += 8f
        canvas.drawLine(totalsX, y, PAGE_W - MARGIN, y, line)
        y += 18f
        val totalPaint = Paint(bold).apply { textSize = 13f }
        canvas.drawText("TOTAL COST:", totalsX, y, totalPaint)
        drawRight(canvas, fmt(session.totalCost), y, totalPaint)
        if (missing > 0) {
            y += 14f
            val note = "Excludes $missing item(s) with cost pending"
            drawRight(canvas, note, y, Paint(pending).apply { textSize = 8.5f })
        }

        y += 60f
        val sigW = 200f
        canvas.drawLine(MARGIN, y, MARGIN + sigW, y, Paint().apply { strokeWidth = 0.8f })
        canvas.drawLine(PAGE_W - MARGIN - sigW, y, PAGE_W - MARGIN, y, Paint().apply { strokeWidth = 0.8f })
        y += 12f
        canvas.drawText("Sent by (signature / date)", MARGIN, y, label)
        canvas.drawText("Received by (signature / date)", PAGE_W - MARGIN - sigW, y, label)

        page?.let { doc.finishPage(it) }
        outFile.parentFile?.mkdirs()
        outFile.outputStream().use { doc.writeTo(it) }
        doc.close()
        return outFile
    }

    private fun drawCell(canvas: Canvas, text: String, col: Int, baseline: Float, paint: Paint) {
        val maxW = colW[col] - 6f
        val t = ellipsize(text, maxW, paint)
        val x = if (col in rightAligned) colX[col] + colW[col] - 4f - paint.measureText(t) else colX[col] + 3f
        canvas.drawText(t, x, baseline, paint)
    }

    /**
     * Draws scannable bars (vector rectangles, crisp when printed) with the code printed underneath.
     * Returns false if the code is too long to fit at a scannable size.
     */
    private fun drawBarcode(canvas: Canvas, bars: BooleanArray, value: String, top: Float, textPaint: Paint): Boolean {
        val available = colW[2] - 4f
        val moduleW = minOf(MAX_MODULE_W, available / (bars.size + 2 * QUIET_MODULES))
        if (moduleW < MIN_MODULE_W) return false

        val totalW = (bars.size + 2 * QUIET_MODULES) * moduleW
        val left = colX[2] + 2f + (available - totalW) / 2
        // White background so the quiet zone stays clean on striped rows.
        canvas.drawRect(left, top, left + totalW, top + BAR_H + 12f, Paint().apply { color = Color.WHITE })

        val black = Paint().apply { color = Color.BLACK; isAntiAlias = false }
        val barTop = top + 2f
        var i = 0
        while (i < bars.size) {
            if (bars[i]) {
                var end = i
                while (end < bars.size && bars[end]) end++
                val x = left + (QUIET_MODULES + i) * moduleW
                canvas.drawRect(x, barTop, x + (end - i) * moduleW, barTop + BAR_H, black)
                i = end
            } else i++
        }
        val tw = textPaint.measureText(value)
        canvas.drawText(value, left + (totalW - tw) / 2, barTop + BAR_H + 8f, textPaint)
        return true
    }

    private fun drawRight(canvas: Canvas, text: String, baseline: Float, paint: Paint) {
        canvas.drawText(text, PAGE_W - MARGIN - 4f - paint.measureText(text), baseline, paint)
    }

    private fun ellipsize(text: String, maxW: Float, paint: Paint): String {
        if (paint.measureText(text) <= maxW) return text
        var end = text.length
        while (end > 0 && paint.measureText(text.substring(0, end) + "…") > maxW) end--
        return text.substring(0, end) + "…"
    }

    private fun wrap(text: String, maxW: Float, paint: Paint): List<String> {
        val result = ArrayList<String>()
        var current = ""
        for (word in text.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxW || current.isEmpty()) {
                current = candidate
            } else {
                result += current
                current = word
            }
        }
        if (current.isNotEmpty()) result += current
        return result.ifEmpty { listOf("") }
    }
}
