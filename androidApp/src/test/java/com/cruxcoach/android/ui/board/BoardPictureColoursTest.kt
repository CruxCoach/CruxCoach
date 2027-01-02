package com.cruxcoach.android.ui.board

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.cruxcoach.domain.board.MoonBoardHoldSets
import com.cruxcoach.domain.board.MoonBoardVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt

/** The bundled board pictures show what the board has, and can be seen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class)
class BoardPictureColoursTest {

    private fun file(name: String) =
        listOf(File("src/main/assets/board_images/$name"), File("androidApp/src/main/assets/board_images/$name")).first { it.exists() }

    private fun picture(name: String): Bitmap = requireNotNull(BitmapFactory.decodeFile(file(name).path)) { name }

    /**
     * The hold sets of the Masters 2019 have three colours: yellow (Original School Holds), black (Hold Set B)
     * and light (Hold Set A and the wooden sets). Three cells of the picture once showed another set's hold (#74).
     */
    @Test
    fun everyCellOfTheMasters2019ShowsAHoldOfItsSet() {
        val picture = picture("moonboard_2019.webp")
        val places = parseMoonBoardLayout(file("moonboard_2019.json").readText()).holds.associateBy { it.holdId }
        val sets = MoonBoardHoldSets.cellSets(MoonBoardVariant.MASTERS_2019)
        assertEquals(198, sets.size)
        val wrong = sets.mapNotNull { (cell, set) ->
            val expected = when (set) {
                ORIGINAL_SCHOOL_HOLDS -> "yellow"
                HOLD_SET_B -> "black"
                else -> "light"
            }
            val place = places.getValue(cell)
            val shown = colourAt(picture, (place.x * picture.width).roundToInt(), (place.y * picture.height).roundToInt())
            "$cell: $shown, not $expected".takeIf { shown != expected }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    private fun colourAt(picture: Bitmap, x: Int, y: Int): String {
        var yellow = 0
        var black = 0
        var light = 0
        for (py in y - REACH..y + REACH) for (px in x - REACH..x + REACH) {
            val c = picture.getPixel(px, py)
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            when {
                r - b > 60 && r > 110 && b < 90 -> yellow++
                r + g + b < 120 -> black++
                r + g + b > 390 -> light++
            }
        }
        return when (maxOf(yellow, black, light)) {
            yellow -> "yellow"
            black -> "black"
            else -> "light"
        }
    }

    /** The holds of the Original stand on the app's own background, so a pale picture is hard to see on a light one. */
    @Test
    fun theOriginalSizesAreAboutEquallyBright() {
        val brightness = KILTER_ORIGINAL_SIZES.associateWith { size -> averageGrey(picture("board_$size.webp")) }
        assertTrue("$brightness", brightness.values.all { it in 110.0..145.0 })
    }

    private fun averageGrey(picture: Bitmap): Double {
        var sum = 0L
        var pixels = 0
        for (y in 0 until picture.height step 4) for (x in 0 until picture.width step 4) {
            val c = picture.getPixel(x, y)
            if (Color.alpha(c) <= 128) continue
            sum += (Color.red(c) + Color.green(c) + Color.blue(c)) / 3
            pixels++
        }
        return sum.toDouble() / pixels
    }

    private companion object {
        const val HOLD_SET_B = 18L
        const val ORIGINAL_SCHOOL_HOLDS = 19L
        const val REACH = 14
        val KILTER_ORIGINAL_SIZES = listOf(7, 8, 10, 14, 27, 28)
    }
}
