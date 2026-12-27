// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

internal enum class HistoryStore(val fileName: String, val table: String, val secondColumn: String?) {
    WORKOUTS("workouts.ndjson", "imported_workout", null),
    HR("hr_samples.ndjson", "imported_hr_sample", "timestamp_sec"),
    BIKE("ordinary_bike_telemetry.ndjson", "imported_bike_telemetry", "active_sec"),
}

internal data class HistoryRowKey(val sessionId: String, val second: Long?)
internal data class HistoryBundleRow(val store: HistoryStore, val key: HistoryRowKey,
    val raw: ByteArray, val value: Map<*, *>)
internal data class HistoryBundleReceipt(
    val archiveSha256: String,
    val counts: Map<HistoryStore, Long>,
    val orphanHr: Long,
    val orphanBike: Long,
    val undefinedCount: Long,
    val manifest: ByteArray,
    val ledger: ByteArray,
    val dataBytes: Long,
)

internal object HistoryBundleReader {
    const val SOURCE_PACKAGE = "com.markrai.fitbaus.trainer"
    const val SOURCE_DATABASE = "fitbaus_trainer_db"
    const val SOURCE_VERSION = 3
    const val MAX_ARCHIVE = 64L * 1024 * 1024
    const val MAX_TOTAL = 256L * 1024 * 1024
    const val MAX_MEMBER = 128L * 1024 * 1024
    const val MAX_ROW = 512 * 1024
    private const val MAX_LEDGER = 512 * 1024
    private const val MAX_MANIFEST = 64 * 1024
    private const val LEDGER = "undefined-properties.json"
    private const val MANIFEST = "manifest.json"

    private val shaPattern = Regex("[0-9a-f]{64}")
    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    fun archiveSha(file: File): String {
        historyRequire(file.isFile && file.length() in 1..MAX_ARCHIVE, "Invalid archive size")
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(32768)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                historyRequire(total <= MAX_ARCHIVE, "Archive size limit exceeded")
                digest.update(buffer, 0, count)
            }
        }
        return hex(digest.digest())
    }

    private data class Member(val bytes: Long, val sha: String)
    private data class LedgerEntry(val store: HistoryStore, val key: HistoryRowKey, val path: List<*>)

    private fun exactKeys(value: Map<*, *>, vararg keys: String) {
        historyRequire(value.keys == keys.toSet(), "Unexpected JSON properties in bundle contract")
    }

    private fun checkHash(value: Any?): String {
        val hash = value.historyString()
        historyRequire(shaPattern.matches(hash), "Invalid SHA-256")
        return hash
    }

    private fun readMember(zip: ZipFile, name: String, max: Int): ByteArray {
        val entry = requireNotNull(zip.getEntry(name))
        historyRequire(entry.size in 0..max.toLong(), "Member size limit exceeded")
        return zip.getInputStream(entry).buffered().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                historyRequire(output.size() + n <= max, "Member size limit exceeded")
                output.write(buffer, 0, n)
            }
            val raw = output.toByteArray()
            historyRequire(raw.size.toLong() == entry.size, "Member size mismatch")
            raw
        }
    }

    private fun key(store: HistoryStore, row: Map<*, *>): HistoryRowKey {
        val sid = row["session_id"].historyString()
        historyRequire(sid.length <= 512, "Session identity too long")
        val second = store.secondColumn?.let { row[it].historySecond() }
        when (store) {
            HistoryStore.WORKOUTS -> {
                val summary = row["summary"].historyObject()
                historyRequire(summary["external_session_id"] == sid, "Workout identity mismatch")
                for (field in listOf("startedAt", "endedAt")) {
                    historyRequire(row[field].historyString() == summary[field], "Workout timestamp mismatch")
                }
            }
            HistoryStore.HR -> historyRequire(row["hr"] is Number, "Invalid HR value")
            HistoryStore.BIKE -> {
                val sample = row["sample"].historyObject()
                historyRequire(sample["sessionId"] == sid && sample["activeSec"].historySecond() == second &&
                    row["athlete_id"].historyString() == sample["athleteId"], "Bike sample identity mismatch")
            }
        }
        return HistoryRowKey(sid, second)
    }

    private fun ledgerEntries(raw: ByteArray): Map<Pair<HistoryStore, HistoryRowKey>, List<LedgerEntry>> {
        val entries = HistoryJson.parse(raw).historyArray()
        historyRequire(entries.size <= 10000, "Undefined ledger entry limit exceeded")
        val seen = HashSet<LedgerEntry>()
        return entries.map { value ->
            val obj = value.historyObject()
            exactKeys(obj, "store", "key", "path")
            val store = HistoryStore.values().firstOrNull { it.fileName == obj["store"].historyString() + ".ndjson" }
                ?: throw HistoryFormatException("Invalid undefined ledger store")
            val key = if (store == HistoryStore.WORKOUTS) HistoryRowKey(obj["key"].historyString(), null)
            else {
                val parts = obj["key"].historyArray()
                historyRequire(parts.size == 2, "Invalid undefined ledger key")
                HistoryRowKey(parts[0].historyString(), parts[1].historySecond())
            }
            val path = obj["path"].historyArray()
            historyRequire(path.isNotEmpty() && path.size <= 64 && path.last() is String &&
                path.all { it is String || (it is Long && it in 0..9007199254740991L) },
                "Invalid undefined ledger path")
            LedgerEntry(store, key, path).also { historyRequire(seen.add(it), "Duplicate undefined ledger path") }
        }.groupBy { it.store to it.key }
    }

    private fun validateLedgerPath(row: Map<*, *>, path: List<*>) {
        var node: Any? = row
        for (part in path.dropLast(1)) {
            val parent = node
            node = when {
                parent is Map<*, *> && part is String && parent.containsKey(part) -> parent[part]
                parent is List<*> && part is Long && part < parent.size.toLong() -> parent[part.toInt()]
                else -> throw HistoryFormatException("Undefined ledger parent missing")
            }
        }
        historyRequire(node is Map<*, *> && !node.containsKey(path.last()), "Undefined ledger property present or invalid")
    }

    private fun streamRows(input: InputStream, member: Member, onRow: (ByteArray) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val line = ByteArrayOutputStream()
        val buffer = ByteArray(32768)
        var size = 0L
        fun finishLine() {
            val raw = line.toByteArray()
            val content = if (raw.lastOrNull() == 13.toByte()) raw.copyOf(raw.size - 1) else raw
            historyRequire(content.isNotEmpty(), "Blank NDJSON row")
            onRow(content)
            line.reset()
        }
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            size += n
            historyRequire(size <= member.bytes, "Member size exceeded")
            digest.update(buffer, 0, n)
            for (index in 0 until n) {
                val b = buffer[index].toInt() and 255
                if (b == 10) finishLine()
                else {
                    historyRequire(line.size() < MAX_ROW, "NDJSON row exceeds console limit")
                    line.write(b)
                }
            }
        }
        if (line.size() > 0) finishLine()
        historyRequire(size == member.bytes && hex(digest.digest()) == member.sha, "NDJSON integrity mismatch")
    }

    fun read(file: File, expectedSha: String, onHeader: (HistoryBundleReceipt) -> Unit = {},
        onRow: (HistoryBundleRow) -> Unit): HistoryBundleReceipt {
        historyRequire(shaPattern.matches(expectedSha) && archiveSha(file) == expectedSha, "Archive SHA-256 mismatch")
        val receipt = ZipFile(file).use { zip ->
            val entries = zip.entries().toList()
            val names = HistoryStore.values().map { it.fileName }.toSet() + setOf(LEDGER, MANIFEST)
            historyRequire(entries.size == names.size && entries.map { it.name }.toSet() == names,
                "Unexpected or duplicate archive members")
            historyRequire(entries.all { !it.isDirectory && it.size in 0..MAX_MEMBER &&
                it.method in setOf(java.util.zip.ZipEntry.STORED, java.util.zip.ZipEntry.DEFLATED) } &&
                entries.sumOf { it.size } <= MAX_TOTAL + MAX_MANIFEST, "Unsupported archive member or size")
            val manifestBytes = readMember(zip, MANIFEST, MAX_MANIFEST)
            val manifest = HistoryJson.parse(manifestBytes).historyObject()
            exactKeys(manifest, "format", "schema_version", "source", "counts", "members",
                "undefined_properties_omitted", "orphan_hr_rows", "orphan_bike_rows")
            historyRequire(manifest["format"] == "fitbaus-workout-history" && manifest["schema_version"] == 1L,
                "Unsupported bundle version")
            val source = manifest["source"].historyObject()
            exactKeys(source, "package_id", "database", "database_version")
            historyRequire(source["package_id"] == SOURCE_PACKAGE && source["database"] == SOURCE_DATABASE &&
                source["database_version"] == SOURCE_VERSION.toLong(), "Unsupported history source")
            val counts = manifest["counts"].historyObject()
            historyRequire(counts.keys == HistoryStore.values().map { it.fileName.removeSuffix(".ndjson") }.toSet(),
                "Unexpected store counts")
            val expectedCounts = HistoryStore.values().associateWith {
                counts[it.fileName.removeSuffix(".ndjson")].historySecond()
            }
            val members = manifest["members"].historyObject()
            historyRequire(members.keys == names - MANIFEST, "Unexpected manifest members")
            val sizes = (names - MANIFEST).associateWith { name ->
                val descriptor = members[name].historyObject()
                exactKeys(descriptor, "bytes", "sha256")
                Member(descriptor["bytes"].historySecond(), checkHash(descriptor["sha256"])).also {
                    historyRequire(it.bytes == zip.getEntry(name).size, "Manifest member size mismatch")
                }
            }
            val ledger = readMember(zip, LEDGER, MAX_LEDGER)
            historyRequire(sha256(ledger) == sizes.getValue(LEDGER).sha, "Undefined ledger integrity mismatch")
            val paths = ledgerEntries(ledger).toMutableMap()
            val undefinedCount = paths.values.sumOf { it.size }.toLong()
            historyRequire(undefinedCount == manifest["undefined_properties_omitted"].historySecond(),
                "Undefined ledger count mismatch")
            val declared = HistoryBundleReceipt(expectedSha, expectedCounts,
                manifest["orphan_hr_rows"].historySecond(), manifest["orphan_bike_rows"].historySecond(),
                undefinedCount, manifestBytes, ledger, sizes.values.sumOf { it.bytes })
            historyRequire(declared.orphanHr <= expectedCounts.getValue(HistoryStore.HR) &&
                declared.orphanBike <= expectedCounts.getValue(HistoryStore.BIKE), "Invalid orphan counts")
            onHeader(declared)
            val workoutIds = HashSet<String>()
            var orphanHr = 0L
            var orphanBike = 0L
            for (store in HistoryStore.values()) {
                var count = 0L
                zip.getInputStream(zip.getEntry(store.fileName)).buffered().use { input ->
                    streamRows(input, sizes.getValue(store.fileName)) { raw ->
                        val row = HistoryJson.parse(raw).historyObject()
                        val key = key(store, row)
                        count++
                        historyRequire(count <= expectedCounts.getValue(store), "Store count exceeded")
                        if (store == HistoryStore.WORKOUTS) {
                            historyRequire(workoutIds.size < 10000 && workoutIds.add(key.sessionId),
                                "Duplicate workout or console workout limit exceeded")
                        } else if (key.sessionId !in workoutIds) {
                            if (store == HistoryStore.HR) orphanHr++ else orphanBike++
                        }
                        paths.remove(store to key)?.forEach { validateLedgerPath(row, it.path) }
                        onRow(HistoryBundleRow(store, key, raw, row))
                    }
                }
                historyRequire(count == expectedCounts.getValue(store), "Store count mismatch")
            }
            historyRequire(paths.isEmpty(), "Undefined ledger refers to missing row")
            historyRequire(orphanHr == declared.orphanHr && orphanBike == declared.orphanBike, "Orphan count mismatch")
            declared
        }
        historyRequire(archiveSha(file) == expectedSha, "Archive changed during import")
        return receipt
    }
}
