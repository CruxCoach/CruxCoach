package com.cruxcoach.communityclient

import java.text.Normalizer

internal actual fun foldForSearch(text: String): String {
    val out = CharArray(text.length)
    for (i in text.indices) out[i] = foldChar(text[i])
    return String(out)
}

/** Lower case without accents (`Ü` → `u`); a character that does not fold to one stays itself, lower case. */
private fun foldChar(c: Char): Char {
    if (c.code < 0x80) return c.lowercaseChar()
    val base = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
    return (if (base.length == 1) base[0] else c).lowercaseChar()
}
