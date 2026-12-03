package cn.allinmc.loom.buildlogic

internal fun Char.isAsciiLetter() = this in 'A'..'Z' || this in 'a'..'z'

internal fun Char.isAsciiAlphanumeric() = isAsciiLetter() || this in '0'..'9'

internal fun Char.isMavenVersionChar() = isAsciiAlphanumeric() || this == '.' || this == '_' || this == '-'

internal fun String.isCandidateId(): Boolean {
    if (length !in 1..64 || !first().isAsciiAlphanumeric() || any { !it.isAsciiAlphanumeric() && it != '_' && it != '-' }) {
        return false
    }
    val upper = uppercase()
    return upper !in setOf("CON", "PRN", "AUX", "NUL") &&
        !(upper.length == 4 && (upper.startsWith("COM") || upper.startsWith("LPT")) && upper.last() in '1'..'9')
}
