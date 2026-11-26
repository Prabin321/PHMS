package com.phms.app.vitals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** VIT-004 limit checks: documented defaults and inclusive boundaries. */
class VitalLimitCheckerTest {
    private fun out(type: VitalType, v1: Double, v2: Double? = null, limits: VitalLimits = type.defaultLimits) =
        VitalLimitChecker.isOutOfLimit(type, v1, v2, limits)

    @Test
    fun defaultsMatchTheDocumentedDemonstrationValues() {
        assertEquals(VitalLimits(VitalRange(90.0, 140.0), VitalRange(60.0, 90.0)), VitalType.BLOOD_PRESSURE.defaultLimits)
        assertEquals(VitalLimits(VitalRange(70.0, 180.0), null), VitalType.GLUCOSE.defaultLimits)
        assertEquals(VitalLimits(VitalRange(0.0, 240.0), null), VitalType.CHOLESTEROL.defaultLimits)
        assertEquals(VitalLimits(VitalRange(50.0, 110.0), null), VitalType.HEART_RATE.defaultLimits)
    }

    @Test
    fun exactLimitsAreWithinAndJustOutsideIsOut() {
        assertFalse(out(VitalType.HEART_RATE, 50.0))
        assertFalse(out(VitalType.HEART_RATE, 110.0))
        assertTrue(out(VitalType.HEART_RATE, 49.9))
        assertTrue(out(VitalType.HEART_RATE, 110.1))
        assertFalse(out(VitalType.GLUCOSE, 70.0))
        assertFalse(out(VitalType.GLUCOSE, 180.0))
        assertTrue(out(VitalType.GLUCOSE, 69.99))
        assertTrue(out(VitalType.GLUCOSE, 180.01))
        assertFalse(out(VitalType.CHOLESTEROL, 240.0))
        assertTrue(out(VitalType.CHOLESTEROL, 240.5))
        assertFalse(out(VitalType.CHOLESTEROL, 50.0)) // Lowest possible reading; default minimum is 0.
    }

    @Test
    fun bloodPressureIsOutIfEitherComponentIsOutside() {
        assertFalse(out(VitalType.BLOOD_PRESSURE, 90.0, 60.0))
        assertFalse(out(VitalType.BLOOD_PRESSURE, 140.0, 90.0))
        assertTrue(out(VitalType.BLOOD_PRESSURE, 141.0, 80.0)) // Systolic high only.
        assertTrue(out(VitalType.BLOOD_PRESSURE, 89.0, 70.0)) // Systolic low only.
        assertTrue(out(VitalType.BLOOD_PRESSURE, 120.0, 91.0)) // Diastolic high only.
        assertTrue(out(VitalType.BLOOD_PRESSURE, 120.0, 59.0)) // Diastolic low only.
        assertTrue(out(VitalType.BLOOD_PRESSURE, 120.0, null)) // Malformed: missing diastolic.
    }

    @Test
    fun customizedLimitsReplaceDefaults() {
        val custom = VitalLimits(VitalRange(60.0, 100.0), null)
        assertTrue(out(VitalType.HEART_RATE, 105.0, limits = custom))
        assertFalse(out(VitalType.HEART_RATE, 105.0))
        assertFalse(out(VitalType.HEART_RATE, 100.0, limits = custom))
    }
}
