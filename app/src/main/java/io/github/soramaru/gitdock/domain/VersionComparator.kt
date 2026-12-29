package io.github.soramaru.gitdock.domain

import java.math.BigInteger
import java.util.Locale

object VersionComparator {
    private val prefix = Regex("^(?:(?:release|android)[-_ ]+|v(?=\\d))+", RegexOption.IGNORE_CASE)
    private val pattern = Regex("^(\\d+(?:[._]\\d+)*)(?:[-._ ]?([a-z][a-z0-9]*(?:[._-][a-z0-9]+)*))?$", RegexOption.IGNORE_CASE)
    private val calendar = Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})(?=$|[+\\-])")
    private val suffixParts = Regex("[a-z]+|\\d+")
    private val buildSuffix = Regex("(?:\\s*\\((?:build\\s*)?\\d+\\)|[-_ ]build[-_. ]?\\d+|(?:-\\d+)?-g[0-9a-f]{7,})$")
    private val suffixPriority = mapOf("dev" to 0, "snapshot" to 0, "alpha" to 1, "a" to 1, "beta" to 2, "b" to 2, "pre" to 3, "preview" to 3, "rc" to 4)
    private val stableSuffixes = setOf("build", "release", "stable", "final", "foss", "fdroid", "github", "gplay", "google", "universal")

    private data class Version(val numbers: List<BigInteger>, val suffix: List<String>)

    private fun parse(value: String): Version? {
        val cleaned = value.trim().replace(prefix, "").substringBefore('+').lowercase(Locale.ROOT)
            .replace(calendar) { it.groupValues.drop(1).joinToString(".") }
            .replace(buildSuffix, "")
        val match = pattern.matchEntire(cleaned) ?: return null
        val parts = suffixParts.findAll(match.groupValues[2]).map { it.value }.toList()
        return Version(match.groupValues[1].split('.', '_').map(String::toBigInteger),
            if (parts.firstOrNull()?.let { it in stableSuffixes } == true) emptyList() else parts)
    }

    fun compare(left: String, right: String): Int? {
        if (left.trim().equals(right.trim(), ignoreCase = true) && left.isNotBlank()) return 0
        val first = parse(left) ?: return null
        val second = parse(right) ?: return null
        repeat(maxOf(first.numbers.size, second.numbers.size)) { index ->
            val order = first.numbers.getOrElse(index) { BigInteger.ZERO }
                .compareTo(second.numbers.getOrElse(index) { BigInteger.ZERO })
            if (order != 0) return order
        }
        if (first.suffix.isEmpty() || second.suffix.isEmpty())
            return first.suffix.isEmpty().compareTo(second.suffix.isEmpty())
        repeat(minOf(first.suffix.size, second.suffix.size)) { index ->
            val firstPart = first.suffix[index]
            val secondPart = second.suffix[index]
            val firstNumber = firstPart.toBigIntegerOrNull()
            val secondNumber = secondPart.toBigIntegerOrNull()
            val order = when {
                firstNumber != null && secondNumber != null -> firstNumber.compareTo(secondNumber)
                firstNumber != null -> -1
                secondNumber != null -> 1
                firstPart in suffixPriority && secondPart in suffixPriority -> suffixPriority.getValue(firstPart).compareTo(suffixPriority.getValue(secondPart))
                else -> firstPart.compareTo(secondPart)
            }
            if (order != 0) return order
        }
        return first.suffix.size.compareTo(second.suffix.size)
    }
}
