package com.fitbaus.bikebridge.host.books

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

internal class BooksVisualTestFixture {
    val payloads = (1..5).map { png(it) }
    val keys = payloads.map(::sha)
    val byDigest = keys.zip(payloads).toMap()
    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun png(color: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val stream = DataOutputStream(output)
        stream.writeInt(0x89504e47.toInt())
        stream.writeInt(0x0d0a1a0a)
        fun chunk(type: String, data: ByteArray) {
            val kind = type.toByteArray(Charsets.US_ASCII)
            stream.writeInt(data.size)
            stream.write(kind)
            stream.write(data)
            stream.writeInt(CRC32().apply { update(kind); update(data) }.value.toInt())
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply { writeInt(1); writeInt(1); write(byteArrayOf(8, 6, 0, 0, 0)) }
        val pixels = ByteArrayOutputStream()
        DeflaterOutputStream(pixels).use { it.write(byteArrayOf(0, color.toByte(), 0, 0, -1)) }
        chunk("IHDR", header.toByteArray())
        chunk("IDAT", pixels.toByteArray())
        chunk("IEND", byteArrayOf())
        return output.toByteArray()
    }

    fun manifest(intervals: List<Triple<Int, Int, Int>> = DEFAULT_INTERVALS, candidate: String = "b".repeat(64)): BooksVisualManifest {
        val images = JSONArray()
        for (digest in intervals.map { keys[it.first] }.distinct().sorted()) {
            images.put(JSONObject().put("png_sha256", digest).put("width", 1).put("height", 1)
                .put("size", byDigest.getValue(digest).size))
        }
        val rows = JSONArray()
        for ((index, interval) in intervals.withIndex()) {
            rows.put(JSONObject().put("occurrence_index", index).put("png_sha256", keys[interval.first])
                .put("earliest_ms", interval.second).put("latest_ms", interval.third).put("method", "within_exact_cue"))
        }
        val value = JSONObject().put("schema", "fitbaus.visual-manifest/v1")
            .put("state", "staged_preview").put("available", true).put("source_id", "home").put("item_id", "book")
            .put("audio_revision", "a".repeat(64)).put("candidate_id", candidate)
            .put("duration_ms", 120_000).put("profile", "large-v3").put("file_id", "42")
            .put("epub_sha256", "c".repeat(64)).put("transcript_sha256", "d".repeat(64))
            .put("render_policy", "static-rgba-png/v2").put("timing_policy", "exact-anchor-bounds/v2")
            .put("edition_verified", false).put("render_qualified", false).put("playback_qualified", false)
            .put("images", images).put("occurrences", rows).put("summary", JSONObject()
                .put("candidate_count", rows.length()).put("unique_png_count", images.length())
                .put("withheld_count", 0).put("withheld_reasons", JSONObject()))
        return requireNotNull(BooksVisualManifest.parse(value.toString(), "home", "book", "a".repeat(64), 120_000))
    }


    companion object {
        val DEFAULT_INTERVALS = listOf(
            Triple(2, 20_000, 21_000), Triple(0, 0, 1_000), Triple(1, 10_000, 11_000),
            Triple(0, 12_000, 13_000), Triple(3, 50_000, 51_000), Triple(4, 90_000, 91_000))
    }
}
