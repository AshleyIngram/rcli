package rcli

import org.jline.terminal.TerminalBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import rcli.document.RcLoader
import rcli.dump.DocumentDump
import rcli.kitty.KittyPlacement
import rcli.play.CellPlayer
import rcli.profile.CliProfile
import rcli.profile.DocumentCheck
import java.awt.Color

class PlayerTest {
    @Test
    fun loadsHelloDocument() {
        val document = fixture("hello.rc")
        assertTrue(document.document.operations.isNotEmpty())
        assertTrue(document.bytes.isNotEmpty())
        val dump = DocumentDump.render(document)
        assertTrue(dump.contains("Hello rcli"), dump)
        assertTrue(dump.contains("TEXT_LAYOUT") || dump.contains("TextData"), dump)
        assertTrue(dump.contains("COLUMN") || dump.contains("ColumnLayout") || dump.contains("hierarchy"), dump)
    }

    @Test
    fun checkPassesAndFailsPerProfile() {
        val hello = fixture("hello.rc")
        val kitty = fixture("kitty.rc")
        val rejected = fixture("rejected.rc")

        val helloBasic = DocumentCheck.check(hello, CliProfile.CLI_BASIC)
        assertTrue(helloBasic.passed, helloBasic.report("hello.rc"))
        val helloKitty = DocumentCheck.check(hello, CliProfile.CLI_KITTY)
        assertTrue(helloKitty.passed, helloKitty.report("hello.rc"))

        val kittyBasic = DocumentCheck.check(kitty, CliProfile.CLI_BASIC)
        assertFalse(kittyBasic.passed)
        assertTrue(kittyBasic.failures.any { it.capability.label == "paths" || it.capability.label == "bitmaps" || it.capability.label == "canvas paint" })
        val kittyReport = kittyBasic.report("kitty.rc")
        assertTrue(kittyReport.contains("result: fail"), kittyReport)
        assertTrue(kittyReport.contains("rejected:"), kittyReport)

        val kittyProfile = DocumentCheck.check(kitty, CliProfile.CLI_KITTY)
        assertTrue(kittyProfile.passed, kittyProfile.report("kitty.rc"))

        val rejectedBasic = DocumentCheck.check(rejected, CliProfile.CLI_BASIC)
        val rejectedKitty = DocumentCheck.check(rejected, CliProfile.CLI_KITTY)
        assertFalse(rejectedBasic.passed)
        assertFalse(rejectedKitty.passed)
        assertTrue(rejectedKitty.failures.any { it.capability.label == "shaders" || it.capability.label == "haptics" || it.capability.label == "pointer-only touch" })
        assertTrue(rejectedKitty.report("rejected.rc").contains("("))
    }

    @Test
    fun dumpMentionsStructureWithoutPlaying() {
        val dump = DocumentDump.render(fixture("hello.rc"))
        assertTrue(dump.contains("operations:"))
        assertTrue(dump.contains("hierarchy:"))
        assertTrue(dump.contains("Click me"))
        assertTrue(dump.contains("Left"))
        assertTrue(dump.contains("Right"))
    }

    @Test
    fun playsTextLayoutOnACellGridAndRunsClick() {
        val player = CellPlayer(fixture("hello.rc"), CliProfile.CLI_BASIC, columns = 80, rows = 24)
        val first = player.frame()
        assertTrue(first.plain.contains("Hello rcli"), first.plain)
        assertTrue(first.plain.contains("Left"), first.plain)
        assertTrue(first.plain.contains("Right"), first.plain)
        assertTrue(first.plain.contains("Click me"), first.plain)
        assertTrue(first.ansi.contains("\u001B["))
        assertTrue(first.clickableCount >= 1)
        assertTrue(player.activateFocused())
        val second = player.frame()
        assertTrue(second.plain.contains("Clicked"), second.plain)
        assertFalse(second.plain.contains("Click me"), second.plain)
    }

    @Test
    fun kittyProfileWithoutKittyStillPlaysCells() {
        val dumb = TerminalBuilder.builder().dumb(true).build()
        dumb.use {
            assertFalse(KittyPlacement.supportsKitty(it))
        }
        val player = CellPlayer(fixture("kitty.rc"), CliProfile.CLI_KITTY, columns = 80, rows = 24, kittySupported = false)
        val frame = player.frame()
        assertTrue(frame.plain.contains("Shape"), frame.plain)
        assertTrue(frame.notices.any { it.contains("does not support the Kitty graphics protocol") }, frame.notices.toString())
        assertFalse(frame.placeOnKitty)
        assertTrue(frame.raster != null)
        val raster = frame.raster!!
        assertTrue(hasOpaquePixel(raster), "expected the path or bitmap to rasterize")
    }

    private fun fixture(name: String) =
        RcLoader.load(
            javaClass.classLoader.getResourceAsStream("fixtures/$name")
                ?: error("missing fixture $name"),
            name,
        )

    private fun hasOpaquePixel(image: java.awt.image.BufferedImage): Boolean {
        for (y in 0 until image.height step 2) {
            for (x in 0 until image.width step 2) {
                val color = Color(image.getRGB(x, y), true)
                if (color.alpha > 200 && (color.red > 40 || color.green > 40 || color.blue > 40)) {
                    return true
                }
            }
        }
        return false
    }
}
