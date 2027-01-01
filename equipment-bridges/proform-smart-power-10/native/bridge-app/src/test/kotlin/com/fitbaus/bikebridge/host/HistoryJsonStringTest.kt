// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HistoryJsonStringTest {
    private fun parse(raw: String): Any? = HistoryJson.parse(raw.toByteArray(Charsets.UTF_8))

    @Test
    fun ordinaryStringsAndEscapesHaveIdenticalDecodedSemantics() {
        val value = parse("""{"plain":"ordinary text","empty":"","escaped":"prefix\"quoted\\slash\/end","unicode":"prefix\u0041\u263A","controls":"\b\f\n\r\t","actual":"café 漢字 😀","array":["",42,1.5,true,null]}""").historyObject()
        assertEquals("ordinary text", value["plain"])
        assertEquals("", value["empty"])
        assertEquals("prefix\"quoted\\slash/end", value["escaped"])
        assertEquals("prefixA☺", value["unicode"])
        assertEquals("\b\u000c\n\r\t", value["controls"])
        assertEquals("café 漢字 😀", value["actual"])
        assertEquals(listOf("", 42L, 1.5, true, null), value["array"])
        assertEquals(mapOf("x" to 1L), parse(" \t\r\n{ \t\"x\"\r:\n1 } \t\r\n"))
        assertEquals("prefix\\", parse("\"prefix\\\\\""))
    }

    @Test
    fun rejectsMalformedPlainAndEscapedStringsWithoutRelaxingValidation() {
        for (raw in listOf(
            "\"unterminated",
            "\"prefix\\",
            "\"prefix\\nunterminated",
            "\"prefix\nsuffix\"",
            "\"prefix\\nthen\nsuffix\"",
            "\"prefix\\q\"",
            "\"prefix\\u123\"",
            "\"prefix\\u12x4\"",
            """{"a":1,"\u0061":2}""",
            "\u00a0null",
            """{"x":1} trailing"""
        )) {
            assertThrows(HistoryFormatException::class.java) { parse(raw) }
        }
        assertThrows(HistoryFormatException::class.java) {
            HistoryJson.parse(byteArrayOf(34, 0xc3.toByte(), 0x28, 34))
        }
    }
}
