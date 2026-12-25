package com.cruxcoach.android.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One German word per meaning: a climb you log is a "Top", several are "Begehungen", the badge says "Geschafft". The
 * English "Send" stood beside them in 16 texts (#153); "senden" only means sending something.
 */
class GermanWordsTest {

    @Test
    fun `no German text says Send`() {
        val files = File("src/main/res/values-de").listFiles { f -> f.name.endsWith(".xml") }.orEmpty()
        assertTrue(files.size > 5, "read from ${File(".").absolutePath}")
        val found = files.sorted().flatMap { file ->
            TEXT.findAll(file.readText()).filter { SEND in it.groupValues[1] }.map { "${file.name}: ${it.value}" }.toList()
        }
        assertEquals(emptyList(), found)
    }

    private companion object {
        val TEXT = Regex("""<(?:string|item)\b[^>]*>(.*?)</(?:string|item)>""", RegexOption.DOT_MATCHES_ALL)
        val SEND = Regex("""\bSends?\b""")
    }
}
