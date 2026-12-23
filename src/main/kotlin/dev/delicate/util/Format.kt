package dev.delicate.util

import kotlin.math.roundToInt

fun oneDecimal(v: Float): String {
    val scaled = (v.coerceAtLeast(0f) * 10f).roundToInt()
    return "${scaled / 10}.${scaled % 10}"
}

fun twoDecimals(v: Float): String {
    val scaled = (v.coerceAtLeast(0f) * 100f).roundToInt()
    val frac = scaled % 100
    return "${scaled / 100}.${if (frac < 10) "0$frac" else "$frac"}"
}

/** 2.5 rather than 2.50, and 20 rather than 20.00: fewer digits to read and less to fit. */
fun trimmedDecimal(v: Float): String {
    val text = "%.2f".format(java.util.Locale.ROOT, v).trimEnd('0')
    return if (text.endsWith('.')) text.dropLast(1) else text
}
