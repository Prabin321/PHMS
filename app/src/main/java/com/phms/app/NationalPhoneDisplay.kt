package com.phms.app

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

internal class NationalPhoneDisplay(private val formatted: String) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(
            AnnotatedString(formatted),
            PhoneDisplayOffsets(text.text, formatted)
        )
}

internal class PhoneDisplayOffsets(private val original: String, private val formatted: String) : OffsetMapping {
    private val inputDigits = digitBoundaries(original)
    private val outputDigits = digitBoundaries(formatted)

    override fun originalToTransformed(offset: Int): Int =
        map(offset, original.length, formatted.length, inputDigits, outputDigits)

    override fun transformedToOriginal(offset: Int): Int =
        map(offset, formatted.length, original.length, outputDigits, inputDigits)

    // Match digits from the end so a dialing prefix in the source does not shift the subscriber number.
    private fun map(offset: Int, fromLength: Int, toLength: Int, from: List<Int>, to: List<Int>): Int {
        if (offset == fromLength) return toLength
        val digit = from.count { it <= offset } + to.size - from.size
        return if (digit <= 0) 0 else to[digit - 1]
    }

    private fun digitBoundaries(value: String): List<Int> =
        value.indices.filter { value[it].isDigit() }.map { it + 1 }
}
