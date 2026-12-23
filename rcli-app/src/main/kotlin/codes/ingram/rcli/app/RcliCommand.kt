package codes.ingram.rcli.app

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.output.MordantHelpFormatter

/** Entry point grouping the `rcli` subcommands. */
internal class RcliCommand : CliktCommand(name = "rcli") {
  init {
    context { helpFormatter = { MordantHelpFormatter(it, showDefaultValues = true) } }
  }

  override fun run() = Unit
}
