package rcli.kitty

import org.jline.terminal.Terminal
import org.jline.terminal.impl.KittyGraphics
import java.awt.image.BufferedImage

/**
 * Kitty detection and image placement go through JLine. JLine 4 is the release that actually
 * ships [KittyGraphics]; the 3.30 line does not contain the graphics classes.
 */
object KittyPlacement {
    fun supportsKitty(terminal: Terminal): Boolean = KittyGraphics().isSupported(terminal)

    fun place(terminal: Terminal, image: BufferedImage) {
        KittyGraphics().displayImage(terminal, image)
        terminal.writer().println()
        terminal.flush()
    }
}
