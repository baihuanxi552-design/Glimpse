package io.glimpse.extractor.x.parser

import kotlin.math.PI
import kotlin.math.floor

/**
 * X Syndication 接口 `token` 计算器（纯 Kotlin 跨平台实现）。
 *
 * 与前端 Embed / JS 标准公式保持逐字符一致：
 * `((Number(id) / 1e15) * Math.PI).toString(36).replace(/(0+|\.)/g, '')`
 *
 * 严格对齐 V8 `DoubleToRadixCString` 算法：
 * 基于 IEEE-754 双精度浮点 `Double.toBits()` 推导相邻可表示浮点步长 `delta`，
 * 以浮点迭代与四舍五入进位输出最短唯一 base-36 字符串。
 */
object XSyndicationToken {
    private const val BASE36_CHARS = "0123456789abcdefghijklmnopqrstuvwxyz"

    fun compute(tweetId: String): String {
        val numeric = tweetId.trim().toDoubleOrNull()
            ?: throw IllegalArgumentException("无效的推文 ID：$tweetId")
        val value = (numeric / 1e15) * PI
        val base36 = doubleToBase36Ecma(value)
        return base36.replace(Regex("(0+|\\.)"), "")
    }

    internal fun doubleToBase36Ecma(value: Double): String {
        if (value.isNaN()) return "NaN"
        if (value == 0.0) return "0"
        if (value.isInfinite()) return if (value > 0) "Infinity" else "-Infinity"

        val negative = value < 0.0
        val absVal = if (negative) -value else value

        var intPart = floor(absVal)
        var frac = absVal - intPart
        val intStr = if (intPart == 0.0) {
            "0"
        } else {
            val sb = StringBuilder()
            while (intPart > 0.0) {
                val rem = (intPart % 36.0).toInt()
                sb.append(BASE36_CHARS[rem])
                intPart = floor(intPart / 36.0)
            }
            sb.reverse().toString()
        }

        val prefix = if (negative) "-" else ""
        if (frac == 0.0) return "$prefix$intStr"

        val nextVal = Double.fromBits(absVal.toBits() + 1L)
        var delta = 0.5 * (nextVal - absVal)
        if (delta == 0.0) delta = Double.MIN_VALUE

        val fracDigits = StringBuilder()
        while (true) {
            frac *= 36.0
            delta *= 36.0
            var dig = floor(frac).toInt()
            frac -= dig
            if (frac > 0.5 || (frac == 0.5 && (dig and 1) != 0)) {
                if (frac + delta > 1.0) {
                    dig++
                    if (dig == 36) {
                        return prefix + carryIntoResult(intStr, fracDigits.toString())
                    }
                }
            }
            fracDigits.append(BASE36_CHARS[dig])
            if (frac < delta || frac + delta > 1.0) break
        }

        val trimmedFrac = fracDigits.toString().trimEnd('0')
        return if (trimmedFrac.isEmpty()) "$prefix$intStr" else "$prefix$intStr.$trimmedFrac"
    }

    private fun carryIntoResult(intStr: String, fracPrefix: String): String {
        val chars = fracPrefix.toCharArray()
        for (i in chars.indices.reversed()) {
            val idx = BASE36_CHARS.indexOf(chars[i])
            if (idx + 1 < 36) {
                chars[i] = BASE36_CHARS[idx + 1]
                val frac = chars.concatToString().trimEnd('0')
                return if (frac.isEmpty()) intStr else "$intStr.$frac"
            }
            chars[i] = '0'
        }
        val intChars = intStr.toCharArray()
        for (i in intChars.indices.reversed()) {
            val idx = BASE36_CHARS.indexOf(intChars[i])
            if (idx + 1 < 36) {
                intChars[i] = BASE36_CHARS[idx + 1]
                return intChars.concatToString()
            }
            intChars[i] = '0'
        }
        return "1" + intChars.concatToString()
    }
}
