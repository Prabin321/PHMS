package com.phms.app.vitals

import com.phms.app.data.VitalSignEntity
import java.math.BigDecimal
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

/** An inclusive range of acceptable numbers. */
internal data class VitalRange(val min: Double, val max: Double) {
    operator fun contains(value: Double): Boolean = value >= min && value <= max
}

/**
 * The four SRA vital-sign types (VIT-001) with their stored code, unit and ranges.
 *
 * Ranges come from docs/engineering.md section 3.2 and are **demonstration values, not medical
 * advice**. `possible*` ranges are what VIT-002 accepts as a plausible measurement;
 * `default*` ranges are the VIT-004 safe limits used until the user customizes them.
 */
internal enum class VitalType(
    val code: String,
    val label: String,
    val unit: String,
    val firstLabel: String,
    val secondLabel: String?,
    val possibleFirst: VitalRange,
    val possibleSecond: VitalRange?,
    val defaultFirst: VitalRange,
    val defaultSecond: VitalRange?
) {
    BLOOD_PRESSURE(
        VitalSignEntity.TYPE_BLOOD_PRESSURE, "Blood pressure", VitalSignEntity.UNIT_MMHG,
        "Systolic", "Diastolic",
        VitalRange(50.0, 300.0), VitalRange(30.0, 200.0),
        VitalRange(90.0, 140.0), VitalRange(60.0, 90.0)
    ),
    GLUCOSE(
        VitalSignEntity.TYPE_GLUCOSE, "Glucose level", VitalSignEntity.UNIT_MG_DL,
        "Glucose", null, VitalRange(10.0, 1000.0), null, VitalRange(70.0, 180.0), null
    ),
    CHOLESTEROL(
        VitalSignEntity.TYPE_CHOLESTEROL, "Cholesterol", VitalSignEntity.UNIT_MG_DL,
        "Cholesterol", null, VitalRange(50.0, 1000.0), null, VitalRange(0.0, 240.0), null
    ),
    HEART_RATE(
        VitalSignEntity.TYPE_HEART_RATE, "Heart rate", VitalSignEntity.UNIT_BPM,
        "Heart rate", null, VitalRange(20.0, 300.0), null, VitalRange(50.0, 110.0), null
    );

    val hasSecondValue: Boolean get() = secondLabel != null

    /**
     * Units the user may enter for this type (SRA §4.2/001, /003). Only the documented unit is
     * supported: no alternative unit (for example mmol/L) has an approved conversion policy, so
     * none is accepted and no value is ever converted. Adding one is a team decision.
     */
    val allowedUnits: List<String> get() = listOf(unit)

    val defaultLimits: VitalLimits get() = VitalLimits(defaultFirst, defaultSecond)

    companion object {
        fun fromCode(code: String): VitalType? = entries.firstOrNull { it.code == code }
    }
}

/** Safe limits for one type; [second] is the diastolic range for blood pressure only. */
internal data class VitalLimits(val first: VitalRange, val second: VitalRange?)

/** VIT-004: inclusive limit check. A value equal to a limit is within limits. */
internal object VitalLimitChecker {
    fun isOutOfLimit(type: VitalType, value1: Double, value2: Double?, limits: VitalLimits): Boolean {
        if (value1 !in limits.first) return true
        if (type.hasSecondValue) {
            val second = requireNotNull(limits.second) { "Blood pressure needs diastolic limits" }
            if (value2 == null || value2 !in second) return true
        }
        return false
    }
}

/**
 * The user's choice between the two occurrences of a local time repeated by a daylight-saving
 * fall-back. It is bound to the exact [date], [time] and [zoneId] it was chosen for and is
 * honoured only while all three still match the entry being validated.
 */
internal data class LocalOccurrence(val date: String, val time: String, val zoneId: String, val offsetSeconds: Int) {
    fun appliesTo(date: String, time: String, zone: ZoneId): Boolean =
        this.date == date.trim() && this.time == time.trim() && zoneId == zone.id

    fun encode(): String = "$date|$time|$zoneId|$offsetSeconds"

    companion object {
        fun decode(text: String?): LocalOccurrence? {
            val parts = text?.split('|') ?: return null
            if (parts.size != 4) return null
            return parts[3].toIntOrNull()?.let { LocalOccurrence(parts[0], parts[1], parts[2], it) }
        }
    }
}

/**
 * What the user entered. Strings, so invalid input can be kept and shown again.
 * [occurrence] is used only for a fall-back repeated time and only if it was chosen for this
 * exact date, time and zone; otherwise the user must choose again.
 */
internal data class VitalReadingInput(
    val typeCode: String,
    val value1: String,
    val value2: String = "",
    val unit: String,
    val date: String,
    val time: String,
    val occurrence: LocalOccurrence? = null
)

internal data class VitalReadingErrors(
    val type: String? = null,
    val value1: String? = null,
    val value2: String? = null,
    val unit: String? = null,
    val date: String? = null,
    val time: String? = null
) {
    val isEmpty: Boolean
        get() = type == null && value1 == null && value2 == null && unit == null && date == null && time == null
}

/** A reading that passed VIT-002. */
internal data class ValidReading(
    val type: VitalType,
    val value1: Double,
    val value2: Double?,
    val unit: String,
    val recordedAt: Long
)

internal sealed interface VitalValidation {
    data class Valid(val reading: ValidReading) : VitalValidation
    data class Invalid(val errors: VitalReadingErrors) : VitalValidation
}

/** Text fields for one type's limits. */
internal data class VitalLimitsInput(
    val typeCode: String,
    val min1: String,
    val max1: String,
    val min2: String = "",
    val max2: String = ""
)

internal data class VitalLimitErrors(
    val type: String? = null,
    val min1: String? = null,
    val max1: String? = null,
    val min2: String? = null,
    val max2: String? = null
) {
    val isEmpty: Boolean get() = type == null && min1 == null && max1 == null && min2 == null && max2 == null
}

internal sealed interface VitalLimitsValidation {
    data class Valid(val type: VitalType, val limits: VitalLimits) : VitalLimitsValidation
    data class Invalid(val errors: VitalLimitErrors) : VitalLimitsValidation
}

/**
 * VIT-002 reading validation and VIT-004 limit-input validation. Pure Kotlin; no Android types.
 */
internal object VitalValidator {
    val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT)
    val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT)

    /** Earliest accepted reading date: a sanity bound against typing mistakes, not an SRA rule. */
    val EARLIEST_DATE: LocalDate = LocalDate.of(1900, 1, 1)

    /** Clock skew tolerated before a reading time counts as "in the future". */
    const val FUTURE_TOLERANCE_MILLIS = 60_000L

    /** Accepted decimal grammar: ASCII digits, optional leading '-', optional '.' plus digits. */
    private val NUMBER = Regex("""^-?[0-9]+(\.[0-9]+)?$""")
    private val DATE_SHAPE = Regex("""^[0-9]{4}-[0-9]{2}-[0-9]{2}$""")
    private val TIME_SHAPE = Regex("""^[0-9]{2}:[0-9]{2}$""")

    const val REQUIRED = "Enter a value"
    const val NOT_A_NUMBER = "Enter a number, for example 120 or 98.6"
    const val SYSTOLIC_NOT_GREATER = "Systolic must be greater than diastolic"
    const val DATE_FORMAT = "Enter the date as YYYY-MM-DD"
    const val TIME_FORMAT = "Enter the time as HH:MM (24-hour)"
    const val FUTURE = "The date and time cannot be in the future"
    const val TOO_EARLY = "Enter a date from 1900 or later"
    const val UNSUPPORTED_TYPE = "Choose a vital-sign type"
    const val MIN_NOT_BELOW_MAX = "Minimum must be less than maximum"
    const val UNIT_REQUIRED = "Choose a unit"
    const val DST_GAP = "This time does not exist on this date because of a daylight-saving change"
    const val AMBIGUOUS = "This time occurs twice on this date. Choose which one"

    fun outsideRange(range: VitalRange, unit: String) =
        "Enter a value from ${format(range.min)} to ${format(range.max)} $unit"

    /** Plain decimal text (never scientific notation) that [parseNumber] reads back exactly. */
    fun format(value: Double): String {
        require(value.isFinite()) { "Not a finite number" }
        val plain = BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
        return if (plain == "-0") "0" else plain
    }

    /** The two offsets of a daylight-saving fall-back repeated local time, else empty. */
    fun ambiguousOffsets(date: String, time: String, zone: ZoneId): List<ZoneOffset> {
        val local = parseDate(date)?.let { d -> parseTime(time)?.let { t -> LocalDateTime.of(d, t) } } ?: return emptyList()
        val offsets = zone.rules.getValidOffsets(local)
        return if (offsets.size > 1) offsets else emptyList()
    }

    private fun parseDate(text: String): LocalDate? {
        val trimmed = text.trim()
        if (!DATE_SHAPE.matches(trimmed)) return null // Four-digit years only; no signs or expanded years.
        return try {
            LocalDate.parse(trimmed, DATE)
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun parseTime(text: String): LocalTime? {
        val trimmed = text.trim()
        if (!TIME_SHAPE.matches(trimmed)) return null
        return try {
            LocalTime.parse(trimmed, TIME)
        } catch (_: DateTimeException) {
            null
        }
    }

    /** Parses a finite decimal number written with digits and an optional '.', or returns null. */
    fun parseNumber(text: String): Double? {
        val trimmed = text.trim()
        if (!NUMBER.matches(trimmed)) return null
        return trimmed.toDouble().takeIf { it.isFinite() }
    }

    private fun numberError(text: String, range: VitalRange, unit: String): Pair<Double?, String?> {
        if (text.isBlank()) return null to REQUIRED
        val value = parseNumber(text) ?: return null to NOT_A_NUMBER
        if (value !in range) return value to outsideRange(range, unit)
        return value to null
    }

    /**
     * VIT-002. [keepInstant] is the stored instant of a reading being edited whose date and time
     * fields were not changed: it is kept exactly (no re-conversion, so no daylight-saving shift).
     */
    fun validateReading(
        input: VitalReadingInput,
        nowMillis: Long,
        zone: ZoneId,
        keepInstant: Long? = null
    ): VitalValidation {
        val type = VitalType.fromCode(input.typeCode)
            ?: return VitalValidation.Invalid(VitalReadingErrors(type = UNSUPPORTED_TYPE))

        val (first, firstError) = numberError(input.value1, type.possibleFirst, type.unit)
        var second: Double? = null
        var secondError: String? = null
        if (type.hasSecondValue) {
            val (value, error) = numberError(input.value2, requireNotNull(type.possibleSecond), type.unit)
            second = value
            secondError = error
        } else if (input.value2.isNotBlank()) {
            secondError = "${type.label} has only one value"
        }
        var systolicError = firstError
        if (type.hasSecondValue && firstError == null && secondError == null && first!! <= second!!) {
            systolicError = SYSTOLIC_NOT_GREATER
        }
        val unitError = when {
            input.unit.isBlank() -> UNIT_REQUIRED
            input.unit !in type.allowedUnits -> "Use ${type.allowedUnits.joinToString(" or ")} for ${type.label.lowercase()}"
            else -> null
        }

        var dateError: String? = null
        var timeError: String? = null
        var recordedAt = 0L
        if (keepInstant != null) {
            recordedAt = keepInstant
        } else {
            val date = parseDate(input.date)
            val time = parseTime(input.time)
            dateError = if (input.date.isBlank()) REQUIRED else if (date == null) DATE_FORMAT else null
            timeError = if (input.time.isBlank()) REQUIRED else if (time == null) TIME_FORMAT else null
            if (date != null && time != null) {
                if (date.isBefore(EARLIEST_DATE)) {
                    dateError = TOO_EARLY
                } else {
                    val local = LocalDateTime.of(date, time)
                    val offsets = zone.rules.getValidOffsets(local)
                    val offset = when (offsets.size) {
                        0 -> null.also { timeError = DST_GAP }
                        1 -> offsets.single()
                        else -> {
                            val chosen = input.occurrence?.takeIf { it.appliesTo(input.date, input.time, zone) }
                            offsets.firstOrNull { it.totalSeconds == chosen?.offsetSeconds }
                                .also { if (it == null) timeError = AMBIGUOUS }
                        }
                    }
                    if (offset != null) {
                        try {
                            recordedAt = local.toInstant(offset).toEpochMilli()
                            if (recordedAt > nowMillis + FUTURE_TOLERANCE_MILLIS) dateError = FUTURE
                        } catch (_: DateTimeException) {
                            dateError = DATE_FORMAT
                        } catch (_: ArithmeticException) {
                            dateError = DATE_FORMAT
                        }
                    }
                }
            }
        }

        val errors = VitalReadingErrors(
            value1 = systolicError, value2 = secondError, unit = unitError, date = dateError, time = timeError
        )
        if (!errors.isEmpty) return VitalValidation.Invalid(errors)
        return VitalValidation.Valid(ValidReading(type, first!!, second, input.unit, recordedAt))
    }

    /**
     * Customized limits: each bound required, a finite number from 0 up to the type's highest
     * possible value, and minimum strictly below maximum. Blood pressure needs both ranges.
     */
    fun validateLimits(input: VitalLimitsInput): VitalLimitsValidation {
        val type = VitalType.fromCode(input.typeCode)
            ?: return VitalLimitsValidation.Invalid(VitalLimitErrors(type = UNSUPPORTED_TYPE))

        fun bound(text: String, possible: VitalRange): Pair<Double?, String?> =
            numberError(text, VitalRange(0.0, possible.max), type.unit)

        val (min1, min1Error) = bound(input.min1, type.possibleFirst)
        val (max1, max1Error0) = bound(input.max1, type.possibleFirst)
        val max1Error = max1Error0 ?: if (min1Error == null && min1!! >= max1!!) MIN_NOT_BELOW_MAX else null
        var min2: Double? = null
        var max2: Double? = null
        var min2Error: String? = null
        var max2Error: String? = null
        if (type.hasSecondValue) {
            val possible = requireNotNull(type.possibleSecond)
            bound(input.min2, possible).let { (v, e) -> min2 = v; min2Error = e }
            bound(input.max2, possible).let { (v, e) -> max2 = v; max2Error = e }
            if (min2Error == null && max2Error == null && min2!! >= max2!!) max2Error = MIN_NOT_BELOW_MAX
        }
        val errors = VitalLimitErrors(min1 = min1Error, max1 = max1Error, min2 = min2Error, max2 = max2Error)
        if (!errors.isEmpty) return VitalLimitsValidation.Invalid(errors)
        val second = if (type.hasSecondValue) VitalRange(min2!!, max2!!) else null
        return VitalLimitsValidation.Valid(type, VitalLimits(VitalRange(min1!!, max1!!), second))
    }
}
