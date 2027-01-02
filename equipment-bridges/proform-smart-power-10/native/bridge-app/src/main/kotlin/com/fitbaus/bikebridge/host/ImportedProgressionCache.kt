// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalDate

internal data class ImportedProgressionContribution(
    val training: List<HistoricalTrainingRide>,
    val windows: List<HistoricalWindow>,
    val observedHr: List<ObservedBandPoint>,
    val observedPower: List<ObservedBandPoint>,
    val recovery: Map<String, List<HistoricalPoint>>,
    val rejected: Map<String, Int>,
    val vo2: Vo2Progression = Vo2Progression(),
)

internal object ImportedProgressionCodec {
    private const val CACHE_VERSION = 2
    const val MAX_BYTES = 2 * 1024 * 1024

    fun key(athlete: String, detailed: Boolean, inventory: List<List<Any?>>): String =
        HistoryBundleReader.sha256(JSONArray(listOf(CACHE_VERSION, HistoricalProgressionPolicy.algorithm,
            athlete, detailed, JSONArray(inventory.map { JSONArray(it) }))).toString().toByteArray(Charsets.UTF_8))

    fun encode(value: ImportedProgressionContribution): ByteArray {
        fun rows(items: List<List<Any?>>) = JSONArray(items.map { JSONArray(it) })
        fun observed(items: List<ObservedBandPoint>) = rows(items.map {
            listOf(it.date.toString(), it.context, it.band, it.mean, it.seconds)
        })
        return JSONObject()
            .put("training", rows(value.training.map {
                listOf(it.date.toString(), it.activeMinutes, it.reportedMinutes, it.zones?.let { zones -> JSONArray(zones) })
            }))
            .put("windows", rows(value.windows.map {
                listOf(it.date.toString(), it.machine, it.resistance, it.watts, it.hr, it.drift, it.actualResistance)
            }))
            .put("observedHr", observed(value.observedHr))
            .put("observedPower", observed(value.observedPower))
            .put("recovery", JSONObject().apply {
                value.recovery.forEach { (context, points) ->
                    put(context, rows(points.map { listOf(it.date.toString(), it.value) }))
                }
            })
            .put("rejected", JSONObject(value.rejected))
            .put("vo2", rows(value.vo2.historical.map {
                listOf(it.endedMs, it.reportedEstimate, it.estimatorVersion, it.protocolVersion,
                    it.fitQuality, it.eligibleStages, it.replay.name)
            }))
            .put("vo2Absent", value.vo2.absent).put("vo2Rejected", value.vo2.rejected)
            .toString().toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray): ImportedProgressionContribution {
        require(bytes.size in 1..MAX_BYTES)
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        fun <T> rows(array: JSONArray, size: Int, convert: (JSONArray) -> T): List<T> =
            (0 until array.length()).map {
                val row = array.getJSONArray(it)
                require(row.length() == size)
                convert(row)
            }
        fun date(row: JSONArray) = LocalDate.parse(row.getString(0))
        fun optional(row: JSONArray, index: Int): Double? =
            if (row.isNull(index)) null else row.getDouble(index).also { require(it.isFinite()) }
        fun finite(row: JSONArray, index: Int): Double = requireNotNull(optional(row, index))
        fun observed(name: String) = rows(root.getJSONArray(name), 5) {
            ObservedBandPoint(date(it), it.getString(1), it.getInt(2), finite(it, 3),
                it.getInt(4).also { seconds -> require(seconds > 0) })
        }
        val recovery = root.getJSONObject("recovery")
        val rejected = root.getJSONObject("rejected")
        return ImportedProgressionContribution(
            rows(root.getJSONArray("training"), 4) {
                val zones = if (it.isNull(3)) null else it.getJSONArray(3).let { values ->
                    require(values.length() == 5)
                    (0 until 5).map { index -> finite(values, index) }
                }
                HistoricalTrainingRide(date(it), optional(it, 1), optional(it, 2), zones)
            },
            rows(root.getJSONArray("windows"), 7) {
                HistoricalWindow(date(it), it.getString(1), it.getInt(2), finite(it, 3), finite(it, 4),
                    optional(it, 5), if (it.isNull(6)) null else it.getInt(6))
            },
            observed("observedHr"),
            observed("observedPower"),
            recovery.keys().asSequence().associateWith { context ->
                rows(recovery.getJSONArray(context), 2) { HistoricalPoint(date(it), finite(it, 1)) }
            }.toSortedMap(),
            rejected.keys().asSequence().associateWith { rejected.getInt(it).also { count -> require(count >= 0) } }
                .toSortedMap(),
            Vo2Progression(rows(root.getJSONArray("vo2"), 7) {
                HistoricalVo2Observation(it.getLong(0).also { n -> require(n > 0) },
                    optional(it, 1)?.also { n -> require(n in 10.0..100.0) },
                    if (it.isNull(2)) null else it.getInt(2),
                    if (it.isNull(3)) null else it.getInt(3),
                    if (it.isNull(4)) null else it.getString(4),
                    if (it.isNull(5)) null else it.getInt(5),
                    Vo2ReplayStatus.valueOf(it.getString(6)))
            }, root.getInt("vo2Absent").also { require(it >= 0) },
                root.getInt("vo2Rejected").also { require(it >= 0) }),
        )
    }

    fun write(output: DataOutputStream, key: String, payload: ByteArray) {
        require(payload.size in 1..MAX_BYTES)
        output.writeUTF(key)
        output.writeInt(payload.size)
        output.writeUTF(HistoryBundleReader.sha256(payload))
        output.write(payload)
        output.flush()
    }

    fun read(input: DataInputStream, key: String): ImportedProgressionContribution? {
        if (input.readUTF() != key) return null
        val size = input.readInt()
        require(size in 1..MAX_BYTES)
        val hash = input.readUTF()
        val bytes = ByteArray(size)
        input.readFully(bytes)
        require(input.read() == -1 && HistoryBundleReader.sha256(bytes) == hash)
        return decode(bytes)
    }
}

internal class ImportedProgressionCache(file: File) {
    private val atomic = AtomicFile(file)

    fun load(key: String): ImportedProgressionContribution? = synchronized(lock) {
        try {
            DataInputStream(atomic.openRead()).use { ImportedProgressionCodec.read(it, key) }
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        } catch (_: org.json.JSONException) {
            null
        }
    }

    fun store(key: String, value: ImportedProgressionContribution) = synchronized(lock) {
        if (Thread.currentThread().isInterrupted) return@synchronized
        val payload = try { ImportedProgressionCodec.encode(value) }
        catch (_: org.json.JSONException) { return@synchronized }
        catch (_: RuntimeException) { return@synchronized }
        if (payload.size !in 1..ImportedProgressionCodec.MAX_BYTES) return@synchronized
        val output = try { atomic.startWrite() } catch (_: IOException) { return@synchronized }
        try {
            ImportedProgressionCodec.write(DataOutputStream(output), key, payload)
            atomic.finishWrite(output)
        } catch (_: IOException) {
            atomic.failWrite(output)
        } catch (_: RuntimeException) {
            atomic.failWrite(output)
        }
    }

    companion object {
        private val lock = Any()
    }
}
