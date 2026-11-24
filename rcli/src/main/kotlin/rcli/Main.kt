package rcli

import org.jline.keymap.BindingReader
import org.jline.keymap.KeyMap
import org.jline.terminal.MouseEvent
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import org.jline.utils.InfoCmp
import rcli.document.RcLoader
import rcli.dump.DocumentDump
import rcli.kitty.KittyPlacement
import rcli.play.CellPlayer
import rcli.profile.CliProfile
import rcli.profile.DocumentCheck
import java.nio.file.Path
import kotlin.system.exitProcess

class Main {
    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            exitProcess(Cli().run(args))
        }
    }
}

class Cli {
    fun run(args: Array<String>): Int = try {
        runCommand(args)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        2
    } catch (error: java.io.IOException) {
        System.err.println(error.message ?: "failed to read the document")
        2
    }

    private fun runCommand(args: Array<String>): Int {
        if (args.isEmpty() || args[0] == "--help" || args[0] == "-h" || args[0] == "help") {
            println(USAGE)
            return if (args.isEmpty()) 2 else 0
        }
        val command = args[0]
        if (command !in setOf("check", "dump", "play")) {
            System.err.println("Unknown command '$command'.")
            System.err.println(USAGE)
            return 2
        }
        var profile = CliProfile.CLI_BASIC
        var columns = 80
        var rows = 24
        val positionals = ArrayList<String>()
        var index = 1
        while (index < args.size) {
            val arg = args[index]
            when {
                arg == "--profile" -> {
                    profile = CliProfile.fromId(required(args, ++index, arg))
                }
                arg.startsWith("--profile=") -> profile = CliProfile.fromId(arg.substringAfter("="))
                arg == "--columns" -> columns = required(args, ++index, arg).toInt()
                arg == "--rows" -> rows = required(args, ++index, arg).toInt()
                arg == "--help" || arg == "-h" -> {
                    println(USAGE)
                    return 0
                }
                arg.startsWith("--") -> throw IllegalArgumentException("Unknown option $arg")
                else -> positionals += arg
            }
            index++
        }
        if (positionals.size > 1) {
            throw IllegalArgumentException("Expected one document path, got ${positionals.size}.")
        }
        val path = positionals.singleOrNull()
        val document = if (path == null || path == "-") {
            RcLoader.load(System.`in`.readBytes(), "stdin")
        } else {
            RcLoader.load(Path.of(path))
        }
        return when (command) {
            "check" -> {
                val result = DocumentCheck.check(document, profile)
                println(result.report(document.sourceName))
                if (result.passed) 0 else 1
            }
            "dump" -> {
                println(DocumentDump.render(document))
                0
            }
            "play" -> play(document, profile, columns, rows)
            else -> 2
        }
    }

    private fun play(
        document: rcli.document.RcDocument,
        profile: CliProfile,
        columns: Int,
        rows: Int,
    ): Int {
        val headless = CellPlayer(document, profile, columns, rows, kittySupported = false)
        if (!headless.check.passed) {
            System.err.println(headless.check.report(document.sourceName))
            return 1
        }
        val terminal = TerminalBuilder.builder().system(true).build()
        terminal.use {
            val kitty = profile == CliProfile.CLI_KITTY && KittyPlacement.supportsKitty(terminal)
            val player = CellPlayer(document, profile, columns, rows, kittySupported = kitty)
            val attributes = terminal.enterRawMode()
            val mouse = terminal.trackMouse(Terminal.MouseTracking.Normal)
            try {
                val keys = KeyMap<String>()
                keys.bind("quit", "q", KeyMap.ctrl('C'), KeyMap.esc())
                keys.bind("next", "\t")
                keys.bind("prev", "\u001b[Z")
                keys.bind("activate", "\r", "\n", " ")
                val mouseKey = KeyMap.key(terminal, InfoCmp.Capability.key_mouse)
                if (mouseKey != null) {
                    keys.bind("mouse", mouseKey)
                }
                val reader = BindingReader(terminal.reader())
                redraw(terminal, player)
                while (true) {
                    val binding = reader.readBinding(keys) ?: continue
                    when (binding) {
                        "quit" -> break
                        "next" -> player.focusNext()
                        "prev" -> player.focusPrevious()
                        "activate" -> player.activateFocused()
                        "mouse" -> if (mouse) {
                            val event = terminal.readMouseEvent(reader::readCharacter, reader.lastBinding)
                            if (event.type == MouseEvent.Type.Released &&
                                event.button == MouseEvent.Button.Button1
                            ) {
                                player.clickCell(event.x - 1, event.y - 1)
                            }
                        }
                    }
                    redraw(terminal, player)
                }
            } finally {
                terminal.trackMouse(Terminal.MouseTracking.Off)
                terminal.attributes = attributes
                terminal.writer().print("\u001b[0m")
                terminal.flush()
            }
        }
        return 0
    }

    private fun redraw(terminal: Terminal, player: CellPlayer) {
        val frame = player.frame()
        val writer = terminal.writer()
        writer.print("\u001b[H\u001b[2J")
        writer.print(frame.ansi)
        writer.println()
        val focus = if (frame.clickableCount == 0) {
            "no click targets"
        } else {
            "focus ${frame.focusedIndex + 1}/${frame.clickableCount}"
        }
        val actions = if (frame.hostActions.isEmpty()) "" else "  actions: ${frame.hostActions.joinToString()}"
        writer.println("rcli play  $focus  tab focus  enter activate  click  q quit$actions")
        for (notice in frame.notices) {
            writer.println(notice)
        }
        val raster = frame.raster
        if (frame.placeOnKitty && raster != null) {
            KittyPlacement.place(terminal, raster)
        }
        terminal.flush()
    }

    private fun required(args: Array<String>, index: Int, name: String): String {
        if (index >= args.size) throw IllegalArgumentException("Missing value for $name")
        return args[index]
    }

    companion object {
        val USAGE = """
            rcli — play AndroidX Remote Compose documents in the terminal

            Usage:
              rcli check [--profile cli-basic|cli-kitty] [file|-]
              rcli dump  [--profile cli-basic|cli-kitty] [file|-]
              rcli play  [--profile cli-basic|cli-kitty] [--columns N] [--rows N] [file|-]

            Profiles:
              cli-basic  cells only; rejects shaders, particles, paths, mesh/3D, bitmaps,
                         canvas paint, haptics, and pointer-only touch
              cli-kitty  cells plus rasterized paint/path/bitmap via Kitty graphics;
                         still rejects shaders, particles, mesh/3D, haptics, and pointer-only touch

            Omitting the file, or passing -, reads the document from stdin.
            check exits 1 when the document uses an operation the profile rejects.
        """.trimIndent()
    }
}
