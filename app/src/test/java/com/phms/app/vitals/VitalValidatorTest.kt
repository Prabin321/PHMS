package com.phms.app.vitals

import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** VIT-002 reading validation and VIT-004 limit-input validation (pure Kotlin). */
class VitalValidatorTest {
    private val zone = ZoneOffset.UTC
    private val now = LocalDateTime.of(2026, 11, 26, 12, 0).toInstant(zone).toEpochMilli()

    private fun input(
        type: VitalType,
        value1: String,
        value2: String = "",
        unit: String = type.unit,
        date: String = "2026-11-26",
        time: String = "08:30"
    ) = VitalReadingInput(type.code, value1, value2, unit, date, time)

    private fun valid(input: VitalReadingInput): ValidReading =
        (VitalValidator.validateReading(input, now, zone) as VitalValidation.Valid).reading

    private fun errors(input: VitalReadingInput): VitalReadingErrors =
        (VitalValidator.validateReading(input, now, zone) as VitalValidation.Invalid).errors

    @Test
    fun allFourTypesAcceptAPlausibleReadingWithTheirUnit() {
        val expectedAt = LocalDateTime.of(2026, 11, 26, 8, 30).toInstant(zone).toEpochMilli()
        val bp = valid(input(VitalType.BLOOD_PRESSURE, "120", "80"))
        assertEquals(120.0, bp.value1, 0.0)
        assertEquals(80.0, bp.value2!!, 0.0)
        assertEquals("mmHg", bp.unit)
        assertEquals(expectedAt, bp.recordedAt)
        assertEquals("mg/dL", valid(input(VitalType.GLUCOSE, "98.6")).unit)
        assertEquals(98.6, valid(input(VitalType.GLUCOSE, " 98.6 ")).value1, 0.0)
        assertEquals("mg/dL", valid(input(VitalType.CHOLESTEROL, "190")).unit)
        val hr = valid(input(VitalType.HEART_RATE, "72"))
        assertEquals("bpm", hr.unit)
        assertNull(hr.value2)
    }

    @Test
    fun missingValuesAreRequired() {
        assertEquals(VitalValidator.REQUIRED, errors(input(VitalType.HEART_RATE, "")).value1)
        assertEquals(VitalValidator.REQUIRED, errors(input(VitalType.HEART_RATE, "   ")).value1)
        val bp = errors(input(VitalType.BLOOD_PRESSURE, "120", ""))
        assertNull(bp.value1)
        assertEquals(VitalValidator.REQUIRED, bp.value2)
        assertEquals(VitalValidator.REQUIRED, errors(input(VitalType.BLOOD_PRESSURE, "", "80")).value1)
    }

    @Test
    fun nonNumericNanAndInfiniteValuesAreRejected() {
        for (text in listOf("abc", "12a", "1,5", "1e3", "NaN", "nan", "Infinity", "-Infinity", "0x10", ".5", "5.", "1.2.3", "--5")) {
            assertEquals(text, VitalValidator.NOT_A_NUMBER, errors(input(VitalType.GLUCOSE, text)).value1)
        }
        assertNull(VitalValidator.parseNumber("NaN"))
        assertNull(VitalValidator.parseNumber("Infinity"))
        assertEquals(-5.0, VitalValidator.parseNumber("-5")!!, 0.0)
    }

    @Test
    fun implausibleValuesUseTheDocumentedPossibleRangesInclusive() {
        // Boundaries are accepted.
        valid(input(VitalType.HEART_RATE, "20"))
        valid(input(VitalType.HEART_RATE, "300"))
        valid(input(VitalType.GLUCOSE, "10"))
        valid(input(VitalType.GLUCOSE, "1000"))
        valid(input(VitalType.CHOLESTEROL, "50"))
        valid(input(VitalType.CHOLESTEROL, "1000"))
        valid(input(VitalType.BLOOD_PRESSURE, "50", "30"))
        valid(input(VitalType.BLOOD_PRESSURE, "300", "200"))
        // Just outside is rejected, as are negatives.
        assertEquals("Enter a value from 20 to 300 bpm", errors(input(VitalType.HEART_RATE, "19.9")).value1)
        assertEquals("Enter a value from 20 to 300 bpm", errors(input(VitalType.HEART_RATE, "300.1")).value1)
        assertEquals("Enter a value from 20 to 300 bpm", errors(input(VitalType.HEART_RATE, "-72")).value1)
        assertEquals("Enter a value from 10 to 1000 mg/dL", errors(input(VitalType.GLUCOSE, "9")).value1)
        assertEquals("Enter a value from 50 to 1000 mg/dL", errors(input(VitalType.CHOLESTEROL, "49")).value1)
        assertEquals("Enter a value from 50 to 300 mmHg", errors(input(VitalType.BLOOD_PRESSURE, "301", "80")).value1)
        assertEquals("Enter a value from 30 to 200 mmHg", errors(input(VitalType.BLOOD_PRESSURE, "120", "29")).value2)
    }

    @Test
    fun bloodPressureNeedsBothValuesAndSystolicAboveDiastolic() {
        assertEquals(VitalValidator.SYSTOLIC_NOT_GREATER, errors(input(VitalType.BLOOD_PRESSURE, "80", "80")).value1)
        assertEquals(VitalValidator.SYSTOLIC_NOT_GREATER, errors(input(VitalType.BLOOD_PRESSURE, "70", "90")).value1)
        valid(input(VitalType.BLOOD_PRESSURE, "80.5", "80"))
        // A second value on a single-value type is malformed.
        assertEquals("Heart rate has only one value", errors(input(VitalType.HEART_RATE, "72", "60")).value2)
    }

    @Test
    fun unitMustMatchTheType() {
        assertEquals("Use bpm for heart rate", errors(input(VitalType.HEART_RATE, "72", unit = "mmHg")).unit)
        assertEquals("Use mg/dL for glucose level", errors(input(VitalType.GLUCOSE, "98", unit = "mmol/L")).unit)
        assertEquals(VitalValidator.UNIT_REQUIRED, errors(input(VitalType.BLOOD_PRESSURE, "120", "80", unit = "")).unit)
        assertEquals(VitalValidator.UNIT_REQUIRED, errors(input(VitalType.HEART_RATE, "72", unit = "  ")).unit)
        assertEquals("Use bpm for heart rate", errors(input(VitalType.HEART_RATE, "72", unit = "BPM")).unit)
        // Every type accepts exactly its documented unit, so no value is reinterpreted.
        for (type in VitalType.entries) assertEquals(listOf(type.unit), type.allowedUnits)
    }

    @Test
    fun dateAndTimeMustBeValidAndNotInTheFuture() {
        assertEquals(VitalValidator.DATE_FORMAT, errors(input(VitalType.HEART_RATE, "72", date = "11/26/2026")).date)
        assertEquals(VitalValidator.DATE_FORMAT, errors(input(VitalType.HEART_RATE, "72", date = "2026-02-30")).date)
        assertEquals(VitalValidator.DATE_FORMAT, errors(input(VitalType.HEART_RATE, "72", date = "2026-13-01")).date)
        assertEquals(VitalValidator.REQUIRED, errors(input(VitalType.HEART_RATE, "72", date = "")).date)
        assertEquals(VitalValidator.TIME_FORMAT, errors(input(VitalType.HEART_RATE, "72", time = "24:00")).time)
        assertEquals(VitalValidator.TIME_FORMAT, errors(input(VitalType.HEART_RATE, "72", time = "8:30 PM")).time)
        assertEquals(VitalValidator.REQUIRED, errors(input(VitalType.HEART_RATE, "72", time = "")).time)
        assertEquals(VitalValidator.FUTURE, errors(input(VitalType.HEART_RATE, "72", time = "12:02")).date)
        assertEquals(VitalValidator.FUTURE, errors(input(VitalType.HEART_RATE, "72", date = "2026-11-27")).date)
        assertEquals(VitalValidator.TOO_EARLY, errors(input(VitalType.HEART_RATE, "72", date = "1899-12-31")).date)
        valid(input(VitalType.HEART_RATE, "72", time = "12:00")) // Now is accepted.
        valid(input(VitalType.HEART_RATE, "72", date = "2024-02-29")) // Leap day.
    }

    @Test
    fun unsupportedTypeIsRejected() {
        val result = VitalValidator.validateReading(
            VitalReadingInput("TEMPERATURE", "37", "", "C", "2026-11-26", "08:00"), now, zone
        )
        assertEquals(VitalValidator.UNSUPPORTED_TYPE, (result as VitalValidation.Invalid).errors.type)
        assertNull(VitalType.fromCode("blood_pressure"))
    }

    @Test
    fun invalidFieldsAreReportedTogether() {
        val all = errors(input(VitalType.BLOOD_PRESSURE, "abc", "", unit = "bpm", date = "x", time = "y"))
        assertEquals(VitalValidator.NOT_A_NUMBER, all.value1)
        assertEquals(VitalValidator.REQUIRED, all.value2)
        assertTrue(all.unit != null)
        assertEquals(VitalValidator.DATE_FORMAT, all.date)
        assertEquals(VitalValidator.TIME_FORMAT, all.time)
    }

    @Test
    fun limitInputsAreValidated() {
        fun limits(type: VitalType, min1: String, max1: String, min2: String = "", max2: String = "") =
            VitalValidator.validateLimits(VitalLimitsInput(type.code, min1, max1, min2, max2))

        val hr = limits(VitalType.HEART_RATE, "55", "100") as VitalLimitsValidation.Valid
        assertEquals(VitalRange(55.0, 100.0), hr.limits.first)
        assertNull(hr.limits.second)
        val bp = limits(VitalType.BLOOD_PRESSURE, "95", "135", "65", "85") as VitalLimitsValidation.Valid
        assertEquals(VitalRange(65.0, 85.0), bp.limits.second)
        // Cholesterol's documented default minimum of 0 is accepted.
        limits(VitalType.CHOLESTEROL, "0", "240") as VitalLimitsValidation.Valid

        fun invalid(result: VitalLimitsValidation) = (result as VitalLimitsValidation.Invalid).errors
        assertEquals(VitalValidator.MIN_NOT_BELOW_MAX, invalid(limits(VitalType.HEART_RATE, "100", "100")).max1)
        assertEquals(VitalValidator.MIN_NOT_BELOW_MAX, invalid(limits(VitalType.HEART_RATE, "120", "100")).max1)
        assertEquals(VitalValidator.REQUIRED, invalid(limits(VitalType.HEART_RATE, "", "100")).min1)
        assertEquals(VitalValidator.NOT_A_NUMBER, invalid(limits(VitalType.HEART_RATE, "NaN", "100")).min1)
        assertEquals("Enter a value from 0 to 300 bpm", invalid(limits(VitalType.HEART_RATE, "50", "301")).max1)
        assertEquals("Enter a value from 0 to 300 bpm", invalid(limits(VitalType.HEART_RATE, "-1", "100")).min1)
        val bpErrors = invalid(limits(VitalType.BLOOD_PRESSURE, "90", "140", "", "90"))
        assertEquals(VitalValidator.REQUIRED, bpErrors.min2)
        assertEquals(VitalValidator.MIN_NOT_BELOW_MAX, invalid(limits(VitalType.BLOOD_PRESSURE, "90", "140", "90", "60")).max2)
        assertEquals(VitalValidator.UNSUPPORTED_TYPE,
            (VitalValidator.validateLimits(VitalLimitsInput("X", "1", "2")) as VitalLimitsValidation.Invalid).errors.type)
    }

    @Test
    fun yearsMustHaveFourDigitsAndBeInTheSupportedRange() {
        for (date in listOf("+10000-01-01", "10000-01-01", "-0001-01-01", "+2026-11-26", "999999999-12-31", "26-11-26", "2026-1-5")) {
            assertEquals(date, VitalValidator.DATE_FORMAT, errors(input(VitalType.HEART_RATE, "72", date = date)).date)
        }
        assertEquals(VitalValidator.TOO_EARLY, errors(input(VitalType.HEART_RATE, "72", date = "0001-01-01")).date)
        assertEquals(VitalValidator.TOO_EARLY, errors(input(VitalType.HEART_RATE, "72", date = "1899-12-31", time = "23:59")).date)
        valid(input(VitalType.HEART_RATE, "72", date = "1900-01-01", time = "00:00"))
        assertEquals(VitalValidator.FUTURE, errors(input(VitalType.HEART_RATE, "72", date = "9999-12-31", time = "23:59")).date)
        assertEquals(VitalValidator.TIME_FORMAT, errors(input(VitalType.HEART_RATE, "72", time = "8:30")).time)
        assertEquals(VitalValidator.TIME_FORMAT, errors(input(VitalType.HEART_RATE, "72", time = "08:30:00")).time)
    }

    @Test
    fun futureBoundaryAllowsOneMinuteOfClockSkew() {
        valid(input(VitalType.HEART_RATE, "72", time = "12:01")) // Exactly now + 60 s.
        assertEquals(VitalValidator.FUTURE, errors(input(VitalType.HEART_RATE, "72", time = "12:02")).date)
    }

    private val chicago = java.time.ZoneId.of("America/Chicago")
    private val chicagoNow = java.time.ZonedDateTime.of(2026, 11, 26, 12, 0, 0, 0, chicago).toInstant().toEpochMilli()

    private fun chicago(date: String, time: String, offset: Int? = null) =
        VitalValidator.validateReading(
            input(VitalType.HEART_RATE, "72", date = date, time = time)
                .copy(occurrence = offset?.let { LocalOccurrence(date, time, chicago.id, it) }),
            chicagoNow, chicago
        )

    @Test
    fun springForwardGapTimesAreRejectedNotShifted() {
        // 2026-03-08 02:00-02:59 does not exist in America/Chicago.
        val gap = chicago("2026-03-08", "02:30") as VitalValidation.Invalid
        assertEquals(VitalValidator.DST_GAP, gap.errors.time)
        assertEquals(VitalValidator.DST_GAP, (chicago("2026-03-08", "02:00") as VitalValidation.Invalid).errors.time)
        val before = (chicago("2026-03-08", "01:59") as VitalValidation.Valid).reading.recordedAt
        val after = (chicago("2026-03-08", "03:00") as VitalValidation.Valid).reading.recordedAt
        assertEquals(60_000L, after - before) // 01:59 CST -> 03:00 CDT is one real minute.
    }

    @Test
    fun fallBackRepeatedTimesNeedAnExplicitOccurrenceAndHonourBoth() {
        // 2026-11-01 01:00-01:59 happens twice in America/Chicago: CDT (-05:00), then CST (-06:00).
        val offsets = VitalValidator.ambiguousOffsets("2026-11-01", "01:30", chicago)
        assertEquals(listOf(-5 * 3600, -6 * 3600), offsets.map { it.totalSeconds })
        assertEquals(VitalValidator.AMBIGUOUS, (chicago("2026-11-01", "01:30") as VitalValidation.Invalid).errors.time)
        assertEquals(VitalValidator.AMBIGUOUS, (chicago("2026-11-01", "01:30", offset = 3600) as VitalValidation.Invalid).errors.time)
        val first = (chicago("2026-11-01", "01:30", -5 * 3600) as VitalValidation.Valid).reading.recordedAt
        val second = (chicago("2026-11-01", "01:30", -6 * 3600) as VitalValidation.Valid).reading.recordedAt
        assertEquals(java.time.Instant.parse("2026-11-01T06:30:00Z").toEpochMilli(), first)
        assertEquals(java.time.Instant.parse("2026-11-01T07:30:00Z").toEpochMilli(), second)
        assertTrue(VitalValidator.ambiguousOffsets("2026-11-01", "02:30", chicago).isEmpty())
        assertTrue(VitalValidator.ambiguousOffsets("2026-02-30", "01:30", chicago).isEmpty())
    }

    @Test
    fun keepInstantSkipsReconversionForUnchangedEdits() {
        val stored = java.time.Instant.parse("2026-11-01T07:30:42.123Z").toEpochMilli() // Second 01:30, with seconds.
        val kept = VitalValidator.validateReading(
            input(VitalType.HEART_RATE, "80", date = "2026-11-01", time = "01:30"), chicagoNow, chicago, keepInstant = stored
        ) as VitalValidation.Valid
        assertEquals(stored, kept.reading.recordedAt)
    }

    @Test
    fun editableNumbersRoundTripWithoutScientificNotation() {
        assertEquals("0.0001", VitalValidator.format(1.0E-4))
        assertEquals("0.00000123", VitalValidator.format(1.23E-6))
        assertEquals("120", VitalValidator.format(120.0))
        assertEquals("98.6", VitalValidator.format(98.6))
        assertEquals("0", VitalValidator.format(-0.0))
        assertEquals("1000", VitalValidator.format(1000.0))
        for (value in listOf(1.0E-4, 0.1 + 0.2, 98.6, 140.25, 1.0E-7, 999.999999, 0.0, 300.0)) {
            val text = VitalValidator.format(value)
            assertFalse(text, text.contains('E') || text.contains('e'))
            assertEquals(text, value, VitalValidator.parseNumber(text)!!, 0.0)
        }
        // Locale-independent grammar: ASCII digits and '.', nothing else.
        assertNull(VitalValidator.parseNumber("1,5"))
        assertNull(VitalValidator.parseNumber("١٢٠")) // Arabic-Indic digits.
        assertNull(VitalValidator.parseNumber("+5"))
    }

    @Test
    fun occurrenceChoiceAppliesOnlyToItsExactDateTimeAndZone() {
        val second = LocalOccurrence("2026-11-01", "01:15", chicago.id, -6 * 3600)
        fun validate(date: String, time: String, zone: java.time.ZoneId, choice: LocalOccurrence?) =
            VitalValidator.validateReading(
                input(VitalType.HEART_RATE, "72", date = date, time = time).copy(occurrence = choice), chicagoNow, zone
            )
        assertEquals(java.time.Instant.parse("2026-11-01T07:15:00Z").toEpochMilli(),
            (validate("2026-11-01", "01:15", chicago, second) as VitalValidation.Valid).reading.recordedAt)
        // Chosen for 01:15, reused for 01:45: not applied, the user must choose again.
        assertEquals(VitalValidator.AMBIGUOUS, (validate("2026-11-01", "01:45", chicago, second) as VitalValidation.Invalid).errors.time)
        // Chosen for another date with the same repeated time (2027 fall-back is 2027-11-07).
        assertEquals(VitalValidator.AMBIGUOUS,
            (VitalValidator.validateReading(input(VitalType.HEART_RATE, "72", date = "2027-11-07", time = "01:15").copy(occurrence = second),
                java.time.ZonedDateTime.of(2027, 11, 26, 12, 0, 0, 0, chicago).toInstant().toEpochMilli(), chicago) as VitalValidation.Invalid).errors.time)
        // Chosen in Chicago, validated in another zone with the same fall-back (New York, -04:00/-05:00).
        val newYork = java.time.ZoneId.of("America/New_York")
        assertEquals(VitalValidator.AMBIGUOUS, (validate("2026-11-01", "01:15", newYork, second.copy(offsetSeconds = -5 * 3600)) as VitalValidation.Invalid).errors.time)
        // Whitespace around the same values still matches; encoding round-trips.
        validate(" 2026-11-01 ", " 01:15 ", chicago, second) as VitalValidation.Valid
        assertEquals(second, LocalOccurrence.decode(second.encode()))
        assertNull(LocalOccurrence.decode("garbage"))
        assertNull(LocalOccurrence.decode(null))
        // A choice never rescues a spring-forward gap.
        assertEquals(VitalValidator.DST_GAP, (validate("2026-03-08", "02:30", chicago,
            LocalOccurrence("2026-03-08", "02:30", chicago.id, -6 * 3600)) as VitalValidation.Invalid).errors.time)
    }
}
