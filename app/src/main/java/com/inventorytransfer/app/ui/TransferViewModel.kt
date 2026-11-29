package com.inventorytransfer.app.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.inventorytransfer.app.data.ColumnMapping
import com.inventorytransfer.app.data.InventoryIndex
import com.inventorytransfer.app.data.InventoryInfo
import com.inventorytransfer.app.data.InventoryRepository
import com.inventorytransfer.app.data.NameMemory
import com.inventorytransfer.app.data.PendingImport
import com.inventorytransfer.app.data.SubmittedTransfer
import com.inventorytransfer.app.data.TransferLine
import com.inventorytransfer.app.data.TransferSession
import com.inventorytransfer.app.data.parseMoney
import com.inventorytransfer.app.pdf.InvoicePdfGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface Screen {
    data object Home : Screen
    data object Transfer : Screen
    data object Scanner : Screen
    data class Done(val invoice: File, val invoiceNumber: String, val session: TransferSession, val updated: Boolean = false) : Screen
    data class CompleteCosts(val transfer: SubmittedTransfer) : Screen
}

/** Where the name shown in the scan dialog came from. */
enum class NameSource { INVENTORY, REMEMBERED, LIST, NONE }

/** The item being added/edited in the scan dialog. */
data class ItemDraft(
    val barcode: String,
    val name: String,
    val nameSource: NameSource,
    val costText: String,
    val qtyText: String,
    /** Set when editing an existing line from the list. */
    val editingLineId: Long? = null,
    /** Set when a newly scanned barcode is already in the list (qty will be added). */
    val existingLine: TransferLine? = null,
)

class TransferViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = InventoryRepository(app)
    private val names = NameMemory(java.io.File(app.filesDir, "item_names.tsv"))
    /** Name saves run one at a time, in order, so the file always ends up with the latest names. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val nameWriter = Dispatchers.IO.limitedParallelism(1)

    var screen by mutableStateOf<Screen>(Screen.Home); private set
    var inventory by mutableStateOf<InventoryIndex?>(null); private set
    var inventoryInfo by mutableStateOf<InventoryInfo?>(repo.inventoryInfo()); private set
    var busy by mutableStateOf<String?>(null); private set
    var message by mutableStateOf<String?>(null)
    var pendingImport by mutableStateOf<PendingImport?>(null); private set
    var session by mutableStateOf<TransferSession?>(repo.loadSession()); private set
    var draft by mutableStateOf<ItemDraft?>(null)
    var invoices by mutableStateOf(repo.invoices()); private set
    var submitted by mutableStateOf(repo.submittedTransfers()); private set
    /** How many item names this phone has remembered. */
    var savedNameCount by mutableIntStateOf(0); private set

    /** Submitted transfers that still have items without a cost. */
    val waitingForCost: List<SubmittedTransfer> get() = submitted.filter { it.session.missingCostCount > 0 }

    val lastFromStore get() = repo.lastFromStore
    val lastToStore get() = repo.lastToStore
    val lastPreparedBy get() = repo.lastPreparedBy

    init {
        viewModelScope.launch {
            busy = "Loading inventory…"
            inventory = withContext(Dispatchers.IO) {
                runCatching { names.load() }
                runCatching { repo.loadInventory() }.getOrNull()
            }
            savedNameCount = names.size
            busy = null
        }
    }

    // ------------------------------------------------------------ import

    fun importFile(uri: Uri) = viewModelScope.launch {
        busy = "Reading file…"
        try {
            pendingImport = withContext(Dispatchers.IO) { repo.readForImport(uri) }
        } catch (e: Exception) {
            message = e.message ?: "Could not read that file."
        } finally {
            busy = null
        }
    }

    fun cancelImport() { pendingImport = null }

    fun confirmImport(sheetIndex: Int, mapping: ColumnMapping) {
        val pending = pendingImport ?: return
        pendingImport = null
        viewModelScope.launch {
            busy = "Importing items…"
            try {
                inventory = withContext(Dispatchers.IO) { repo.completeImport(pending, sheetIndex, mapping) }
                inventoryInfo = repo.inventoryInfo()
                message = "Imported ${inventory?.size ?: 0} items."
            } catch (e: Exception) {
                message = e.message ?: "Import failed."
            } finally {
                busy = null
            }
        }
    }

    // ------------------------------------------------------------ transfer

    fun startTransfer(from: String, to: String, preparedBy: String) {
        repo.lastFromStore = from
        repo.lastToStore = to
        repo.lastPreparedBy = preparedBy
        updateSession(TransferSession(from.trim(), to.trim(), preparedBy.trim(), System.currentTimeMillis()))
        screen = Screen.Transfer
    }

    fun resumeTransfer() { if (session != null) screen = Screen.Transfer }

    fun cancelTransfer() {
        updateSession(null)
        screen = Screen.Home
    }

    fun openScanner() { screen = Screen.Scanner }

    fun closeScanner() { screen = Screen.Transfer }

    /** Called by the camera scanner, a hardware (keyboard) scanner or manual entry. */
    fun onBarcode(raw: String) {
        val code = raw.trim()
        if (code.isEmpty()) return
        screen = Screen.Transfer
        val item = inventory?.lookup(code)
        val remembered = names.lookup(code)
        val existing = session?.lines?.firstOrNull { it.barcode == code }
        // A name the user typed or corrected earlier wins over the inventory file.
        val (name, source) = when {
            existing != null -> existing.name to NameSource.LIST
            remembered != null -> remembered to NameSource.REMEMBERED
            !item?.name.isNullOrBlank() -> item!!.name to NameSource.INVENTORY
            else -> "" to NameSource.NONE
        }
        draft = ItemDraft(
            barcode = code,
            name = name,
            nameSource = source,
            costText = (existing?.unitCost ?: item?.cost)?.toPlainString().orEmpty(),
            qtyText = "1",
            existingLine = existing,
        )
    }

    fun editLine(line: TransferLine) {
        draft = ItemDraft(
            barcode = line.barcode,
            name = line.name,
            nameSource = NameSource.LIST,
            costText = line.unitCost?.toPlainString().orEmpty(),
            qtyText = line.qty.toString(),
            editingLineId = line.id,
        )
    }

    /** Returns an error message, or null if the draft was saved. */
    fun saveDraft(d: ItemDraft, scanNext: Boolean): String? {
        val s = session ?: return "No transfer in progress."
        val qty = d.qtyText.trim().toIntOrNull()
        // A blank cost is allowed: the item is marked "cost needed" and can be priced later.
        val cost = parseMoney(d.costText)
        if (d.name.isBlank()) return "Enter the item name."
        if (qty == null || qty <= 0) return "Enter a quantity of 1 or more."
        if (d.costText.isNotBlank() && cost == null) return "Enter a valid cost, or leave it blank to add later."

        val lines = s.lines.toMutableList()
        when {
            d.editingLineId != null -> {
                val i = lines.indexOfFirst { it.id == d.editingLineId }
                if (i >= 0) lines[i] = lines[i].copy(name = d.name.trim(), qty = qty, unitCost = cost)
            }
            d.existingLine != null -> {
                val i = lines.indexOfFirst { it.id == d.existingLine.id }
                if (i >= 0) {
                    val old = lines.removeAt(i)
                    lines.add(0, old.copy(name = d.name.trim(), qty = old.qty + qty, unitCost = cost))
                }
            }
            else -> lines.add(0, TransferLine(System.nanoTime(), d.barcode, d.name.trim(), qty, cost))
        }
        updateSession(s.copy(lines = lines))
        rememberName(d.barcode, d.name)
        draft = null
        if (scanNext) screen = Screen.Scanner
        return null
    }

    fun removeLine(id: Long) {
        val s = session ?: return
        updateSession(s.copy(lines = s.lines.filterNot { it.id == id }))
        draft = null
    }

    fun submit() {
        val s = session ?: return
        if (s.lines.isEmpty()) { message = "Scan at least one item first."; return }
        viewModelScope.launch {
            busy = "Creating invoice…"
            try {
                val number = "TR-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) +
                    "-" + repo.nextInvoiceNumber().toString().padStart(4, '0')
                val safeTo = s.toStore.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(30)
                val file = File(repo.invoiceDir, if (safeTo.isEmpty()) "$number.pdf" else "${number}_$safeTo.pdf")
                val createdAt = System.currentTimeMillis()
                withContext(Dispatchers.IO) {
                    InvoicePdfGenerator.generate(s, number, file, createdAt)
                    repo.saveSubmitted(SubmittedTransfer(number, file.name, createdAt, null, s))
                }
                updateSession(null)
                refreshInvoices()
                screen = Screen.Done(file, number, s)
            } catch (e: Exception) {
                message = "Could not create the invoice: ${e.message}"
            } finally {
                busy = null
            }
        }
    }

    fun goHome() {
        refreshInvoices()
        screen = Screen.Home
    }

    fun deleteInvoice(file: File) {
        repo.deleteInvoice(file)
        refreshInvoices()
    }

    // ------------------------------------------------------------ adding costs after submitting

    fun openCompleteCosts(t: SubmittedTransfer) { screen = Screen.CompleteCosts(t) }

    /** Applies the entered costs (null = still unknown) and rebuilds the same invoice. */
    fun saveCosts(t: SubmittedTransfer, costs: Map<Long, BigDecimal?>) {
        val session = t.session.copy(lines = t.session.lines.map { l ->
            if (costs.containsKey(l.id)) l.copy(unitCost = costs[l.id]) else l
        })
        viewModelScope.launch {
            busy = "Updating invoice…"
            try {
                val updated = t.copy(session = session, updatedAt = System.currentTimeMillis())
                val file = repo.pdfFor(updated)
                withContext(Dispatchers.IO) {
                    InvoicePdfGenerator.generate(session, t.invoiceNumber, file, t.createdAt, updated.updatedAt)
                    repo.saveSubmitted(updated)
                }
                refreshInvoices()
                screen = Screen.Done(file, t.invoiceNumber, session, updated = true)
            } catch (e: Exception) {
                message = "Could not update the invoice: ${e.message}"
            } finally {
                busy = null
            }
        }
    }

    /** Saves the name for next time, unless it simply matches the inventory file. */
    private fun rememberName(barcode: String, name: String) {
        val inventoryName = inventory?.lookup(barcode)?.name?.takeIf { it.isNotBlank() }
        viewModelScope.launch(nameWriter) {
            runCatching { names.remember(barcode, name, inventoryName) }
            withContext(Dispatchers.Main) { savedNameCount = names.size }
        }
    }

    // ------------------------------------------------------------ sharing saved names between phones

    /** Writes the saved names to a CSV file and hands it to [onReady] for sharing. */
    fun exportNames(onReady: (File) -> Unit) = viewModelScope.launch {
        try {
            val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val file = File(File(getApplication<Application>().cacheDir, "exports"), "saved_item_names_$stamp.csv")
            withContext(nameWriter) { names.exportCsv(file) }
            onReady(file)
        } catch (e: Exception) {
            message = "Could not create the file: ${e.message}"
        }
    }

    fun importNames(uri: Uri) = viewModelScope.launch {
        busy = "Importing names…"
        try {
            val result = withContext(nameWriter) { names.importRows(repo.readRows(uri)) }
            savedNameCount = names.size
            message = buildString {
                append("Names imported.\n\n")
                append("New: ${result.added}\n")
                append("Updated: ${result.updated}\n")
                append("Already up to date: ${result.unchanged}")
            }
        } catch (e: Exception) {
            message = e.message ?: "Could not import that file."
        } finally {
            busy = null
        }
    }

    private fun refreshInvoices() {
        invoices = repo.invoices()
        submitted = repo.submittedTransfers()
    }

    private fun updateSession(s: TransferSession?) {
        session = s
        repo.saveSession(s)
    }
}
