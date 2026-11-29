package com.inventorytransfer.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NameMemoryTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun memory(file: File) = NameMemory(file).apply { load() }

    @Test fun remembersNewNameAcrossRestarts() {
        val file = File(tmp.root, "names.tsv")
        memory(file).remember("012345678905", "Homemade Samosa", inventoryName = null)
        val reloaded = memory(file)
        assertEquals("Homemade Samosa", reloaded.lookup("012345678905"))
        // Same barcode variations as the inventory lookup
        assertEquals("Homemade Samosa", reloaded.lookup("0012345678905"))
        assertEquals("Homemade Samosa", reloaded.lookup("12345678905"))
    }

    @Test fun laterChangeReplacesName() {
        val file = File(tmp.root, "names.tsv")
        val m = memory(file)
        m.remember("04963406", "Coke Can", null)
        m.remember("04963406", "Coca-Cola 12oz Can", null)
        assertEquals("Coca-Cola 12oz Can", memory(file).lookup("04963406"))
    }

    @Test fun nameMatchingInventoryIsNotStored() {
        val file = File(tmp.root, "names.tsv")
        val m = memory(file)
        m.remember("111", "Chips", inventoryName = "Chips")
        assertNull(m.lookup("111"))
        m.remember("111", "Chips Large", inventoryName = "Chips")
        assertEquals("Chips Large", m.lookup("111"))
        // Changing it back to the file's name drops the override
        m.remember("111", "Chips", inventoryName = "Chips")
        assertNull(memory(file).lookup("111"))
    }

    // ------------------------------------------------------------ sharing between phones

    private fun transfer(from: NameMemory, to: NameMemory): NameMergeResult {
        val csv = File(tmp.root, "export_${System.nanoTime()}.csv")
        from.exportCsv(csv)
        return to.importRows(SpreadsheetReader.readCsv(csv.inputStream()))
    }

    @Test fun namesMoveToAnotherPhone() {
        val phoneA = memory(File(tmp.root, "a.tsv"))
        val phoneB = memory(File(tmp.root, "b.tsv"))
        phoneA.remember("012345678905", "Samosa, Veg \"Large\"", null, now = 100)
        phoneA.remember("04963406", "Coke Can", null, now = 100)

        val result = transfer(phoneA, phoneB)
        assertEquals(NameMergeResult(added = 2, updated = 0, unchanged = 0), result)
        assertEquals("Samosa, Veg \"Large\"", phoneB.lookup("012345678905"))
        assertEquals("Coke Can", memory(File(tmp.root, "b.tsv")).lookup("04963406")) // persisted on B
    }

    @Test fun newestNameWins() {
        val phoneA = memory(File(tmp.root, "a.tsv"))
        val phoneB = memory(File(tmp.root, "b.tsv"))
        phoneA.remember("111111", "Old name", null, now = 100)
        phoneB.remember("111111", "Newer name", null, now = 200)
        phoneA.remember("222222", "Newer on A", null, now = 300)
        phoneB.remember("222222", "Older on B", null, now = 50)

        val result = transfer(phoneA, phoneB)
        assertEquals("Newer name", phoneB.lookup("111111"))
        assertEquals("Newer on A", phoneB.lookup("222222"))
        assertEquals(NameMergeResult(added = 0, updated = 1, unchanged = 1), result)
    }

    @Test fun droppedNameReachesOtherPhone() {
        val phoneA = memory(File(tmp.root, "a.tsv"))
        val phoneB = memory(File(tmp.root, "b.tsv"))
        phoneA.remember("333333", "Typo nme", null, now = 100)
        transfer(phoneA, phoneB)
        // Changed back to the inventory file's name on phone A
        phoneA.remember("333333", "Real Name", inventoryName = "Real Name", now = 200)
        transfer(phoneA, phoneB)
        assertNull(phoneB.lookup("333333"))
    }

    @Test fun importsHandMadeList() {
        val m = memory(File(tmp.root, "a.tsv"))
        m.remember("444444", "Old", null, now = 100)
        val rows = listOf(listOf("UPC", "Description"), listOf("444444", "From spreadsheet"), listOf("555555", "Another"))
        val result = m.importRows(rows, now = 1000)
        assertEquals(NameMergeResult(added = 1, updated = 1, unchanged = 0), result)
        assertEquals("From spreadsheet", m.lookup("444444"))
    }

    @Test fun readsFilesSavedBeforeTimestamps() {
        val file = File(tmp.root, "old.tsv")
        file.writeText("12345678905\tLegacy Name\n")
        assertEquals("Legacy Name", memory(file).lookup("012345678905"))
    }
}
