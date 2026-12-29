package codes.ingram.rcli.app

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.NoOpCliktCommand
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.subcommands

/** Creates the configured `rcli` root command with all registered subcommands. */
public fun createRcliCommand(): CliktCommand =
  object : NoOpCliktCommand(name = "rcli") {
      override fun help(context: Context): String =
        "Render and inspect Android RemoteCompose (.rc) documents in the terminal."
    }
    .subcommands(InspectCommand(), RenderCommand(), PlayCommand(), StreamCommand(), DemoCommand())

/** JVM application entry point for the `rcli` CLI. */
public fun main(args: Array<String>) {
  createRcliCommand().main(args)
}
