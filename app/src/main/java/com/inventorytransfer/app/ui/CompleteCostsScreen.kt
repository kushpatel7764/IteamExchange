package com.inventorytransfer.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.inventorytransfer.app.data.SubmittedTransfer
import com.inventorytransfer.app.data.parseMoney
import com.inventorytransfer.app.pdf.InvoicePdfGenerator.fmt
import java.math.BigDecimal
import java.math.RoundingMode

/** Fill in costs that were skipped when the transfer was submitted, then rebuild the invoice. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompleteCostsScreen(vm: TransferViewModel, transfer: SubmittedTransfer) {
    val s = transfer.session
    // Items still missing a cost first, so they are easy to find.
    val lines = remember(transfer) { s.lines.sortedBy { it.unitCost != null } }
    val costText = remember(transfer) {
        mutableStateMapOf<Long, String>().apply { s.lines.forEach { put(it.id, it.unitCost?.toPlainString().orEmpty()) } }
    }
    BackHandler { vm.goHome() }

    val invalid = costText.filterValues { it.isNotBlank() && parseMoney(it) == null }.keys
    val stillMissing = costText.values.count { it.isBlank() }
    val total = lines.fold(BigDecimal.ZERO) { acc, l ->
        val c = parseMoney(costText[l.id].orEmpty()) ?: return@fold acc
        acc + c.multiply(BigDecimal(l.qty)).setScale(2, RoundingMode.HALF_UP)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Add costs", style = MaterialTheme.typography.titleLarge)
                        Text("${transfer.invoiceNumber} • ${s.fromStore} → ${s.toStore}", style = MaterialTheme.typography.bodySmall)
                    }
                },
                navigationIcon = { IconButton(onClick = vm::goHome) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (stillMissing > 0) "$stillMissing item(s) still need a cost" else "All costs entered",
                            color = if (stillMissing > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Text("Total ${fmt(total)}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = { vm.saveCosts(transfer, costText.mapValues { parseMoney(it.value) }) },
                        enabled = invalid.isEmpty(),
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) { Text("Save & update invoice") }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    "Enter the unit cost for each item you now know. Leave the rest blank to add them later.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            items(lines, key = { it.id }) { line ->
                val text = costText[line.id].orEmpty()
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(line.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(line.barcode, style = MaterialTheme.typography.bodySmall)
                            Text("Qty ${line.qty}", style = MaterialTheme.typography.bodyMedium)
                            if (text.isBlank()) {
                                Spacer(Modifier.height(4.dp))
                                CostNeededTag()
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedTextField(
                            value = text,
                            onValueChange = { costText[line.id] = it },
                            label = { Text("Unit cost") },
                            prefix = { Text("$") },
                            singleLine = true,
                            isError = line.id in invalid,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                            modifier = Modifier.width(130.dp),
                        )
                    }
                }
            }
        }
    }
}
