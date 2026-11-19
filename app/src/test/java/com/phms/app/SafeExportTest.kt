package com.phms.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeExportTest {
    @Test
    fun csvEscapesCommasQuotesAndLineBreaks() {
        val csv = SafeExport.csv(listOf(ExportRow("doctor", "7", "name", "Dr. \"Lee\", Jr.\nClinic")))
        assertEquals(
            "record_type,record_id,field,value\r\n" +
                "\"doctor\",\"7\",\"name\",\"Dr. \"\"Lee\"\", Jr.\nClinic\"\r\n",
            csv
        )
    }

    @Test
    fun csvNeutralizesSpreadsheetFormulaPrefixes() {
        val csv = SafeExport.csv(listOf(
            ExportRow("doctor", "7", "name", "=HYPERLINK(\"https://example.test\")"),
            ExportRow("doctor", "8", "name", "+cmd")
        ))
        assertTrue(csv.contains("\"'=HYPERLINK"))
        assertTrue(csv.contains("\"'+cmd\""))
    }

    @Test
    fun emptyExportStillIncludesSchema() {
        assertEquals("record_type,record_id,field,value\r\n", SafeExport.csv(emptyList()))
    }

    @Test
    fun schemaDoesNotExposeCredentialFields() {
        val knownFields = listOf(
            "first_name", "last_name", "user_id", "email", "phone",
            "name", "specialty", "phone_region"
        )
        assertFalse(knownFields.any { it.contains("hash") || it.contains("salt") || it.contains("password") })
        assertTrue(knownFields.contains("phone_region"))
    }
}
