package com.inventorytransfer.app.data

import java.io.File

data class NameMergeResult(val added: Int, val updated: Int, val unchanged: Int)

/**
 * Item names the user typed or corrected, keyed by barcode. These win over the
 * imported inventory file and survive re-importing it.
 *
 * Every entry records when it was last changed, so lists shared between phones
 * can be merged with the newest name winning. A blank name marks a name that was
 * deliberately dropped (changed back to the inventory file's name), so that
 * change also reaches other phones.
 */
class NameMemory(private val file: File) {

    private data class Entry(val name: String, val updatedAt: Long)

    private val names = HashMap<String, Entry>()

    /** Number of names currently in use (dropped names not counted). */
    val size: Int get() = synchronized(names) { names.values.count { it.name.isNotEmpty() } }

    fun load() {
        if (!file.exists()) return
        val loaded = HashMap<String, Entry>()
        file.bufferedReader().useLines { lines ->
            for (line in lines) {
                val parts = line.split('\t')
                if (parts.size < 2 || parts[0].isEmpty()) continue
                // Files written before timestamps were added have no third column.
                loaded[parts[0]] = Entry(parts[1], parts.getOrNull(2)?.toLongOrNull() ?: 0L)
            }
        }
        synchronized(names) { names.putAll(loaded) }
    }

    /** Matches the same barcode variations as [InventoryIndex.lookup] (leading zeros, check digit, UPC-E). */
    fun lookup(barcode: String): String? = synchronized(names) {
        InventoryIndex.candidateKeys(barcode).firstNotNullOfOrNull { k -> names[k]?.name?.takeIf { it.isNotEmpty() } }
    }

    /**
     * Remembers [name] for [barcode]. If it is the same as the inventory file's name
     * (or blank), the remembered name is dropped so the file's name is used again.
     */
    fun remember(barcode: String, name: String, inventoryName: String?, now: Long = System.currentTimeMillis()) {
        val key = InventoryIndex.normalize(barcode) ?: return
        val clean = clean(name)
        val changed = synchronized(names) {
            val before = names[key]
            val dropping = clean.isEmpty() || clean == inventoryName?.trim()
            when {
                dropping && (before == null || before.name.isEmpty()) -> false
                dropping -> { names[key] = Entry("", now); true }
                before?.name == clean -> false
                else -> { names[key] = Entry(clean, now); true }
            }
        }
        if (changed) save()
    }

    // ------------------------------------------------------------ sharing between phones

    /** Writes every saved name (including dropped ones) as a CSV file to send to another phone. */
    fun exportCsv(out: File) {
        val snapshot = synchronized(names) { names.toSortedMap() }
        out.parentFile?.mkdirs()
        out.bufferedWriter().use { w ->
            w.append("Barcode,Name,UpdatedAt\n")
            snapshot.forEach { (k, e) ->
                w.append(csv(k)).append(',').append(csv(e.name)).append(',').append(e.updatedAt.toString()).append('\n')
            }
        }
    }

    /**
     * Merges names from another phone's export (or any spreadsheet with barcode and name
     * columns). For a barcode both phones know, the more recently changed name wins.
     */
    fun importRows(rows: List<List<String>>, now: Long = System.currentTimeMillis()): NameMergeResult {
        val d = ColumnDetector.detect(rows)
        val upcCol = d.upcCol ?: throw UnsupportedFileException("Couldn't find a barcode column in this file.")
        val nameCol = d.nameCol ?: throw UnsupportedFileException("Couldn't find a name column in this file.")
        val header = rows.getOrNull(d.headerRow).orEmpty()
        val updatedCol = header.indexOfFirst { it.trim().lowercase().startsWith("updated") }.takeIf { it >= 0 }

        var added = 0
        var updated = 0
        var unchanged = 0
        synchronized(names) {
            for (r in rows.drop(d.headerRow + 1)) {
                val key = InventoryIndex.normalize(r.getOrNull(upcCol).orEmpty()) ?: continue
                val name = clean(r.getOrNull(nameCol).orEmpty())
                // A hand-made list has no timestamps: treat its names as brand new and ignore blanks.
                val at = if (updatedCol != null) r.getOrNull(updatedCol)?.trim()?.toLongOrNull() ?: 0L else now
                if (name.isEmpty() && updatedCol == null) continue

                val existing = names[key]
                when {
                    existing == null -> if (name.isNotEmpty()) { names[key] = Entry(name, at); added++ }
                    existing.name == name -> unchanged++
                    at > existing.updatedAt -> { names[key] = Entry(name, at); updated++ }
                    else -> unchanged++
                }
            }
        }
        if (added + updated > 0) save()
        return NameMergeResult(added, updated, unchanged)
    }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

    private fun csv(s: String) =
        if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    private fun save() {
        val snapshot = synchronized(names) { names.toMap() }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.bufferedWriter().use { w ->
            snapshot.forEach { (k, e) -> w.append(k).append('\t').append(e.name).append('\t').append(e.updatedAt.toString()).append('\n') }
        }
        tmp.renameTo(file)
    }
}
