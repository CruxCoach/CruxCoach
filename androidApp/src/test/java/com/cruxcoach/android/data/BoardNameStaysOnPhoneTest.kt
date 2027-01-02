package com.cruxcoach.android.data

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A board's own name is for display on this phone. Nothing that advertises,
 * shares, relays, backs up or logs may read it, so every file that does is named
 * here. A new entry needs the answer to "can the name leave the phone there?".
 */
class BoardNameStaysOnPhoneTest {
    private val sources = listOf(File("src/main/java"), File("androidApp/src/main/java")).first { it.isDirectory }

    @Test
    fun `only storage and the connection surfaces read the own name`() {
        val readers = Regex("""\bcustomName\b|\bshownNameOf\b|\bconnectedBoardShownName\b|\bdata\.shownName\b""")
        val files = sources.walkTopDown().filter { it.extension == "kt" && readers.containsMatchIn(it.readText()) }
            .map { it.name }.toSortedSet()
        assertEquals(
            sortedSetOf(
                "BleConnectionSheet.kt",
                "BleConnectionViewModel.kt",
                "BoardCleaningViewModel.kt",
                "BoardNameUi.kt",
                "RememberedBoards.kt",
                "UserPreferences.kt",
            ),
            files,
        )
    }

    @Test
    fun `none of them logs a board name`() {
        val names = Regex("""Log\.\w\(.*(customName|shownName|ShownName|renameBoard)""")
        val lines = sources.walkTopDown().filter { it.extension == "kt" }.flatMap { file -> file.readLines().filter(names::containsMatchIn) }
        assertEquals(emptyList(), lines.toList())
    }
}
