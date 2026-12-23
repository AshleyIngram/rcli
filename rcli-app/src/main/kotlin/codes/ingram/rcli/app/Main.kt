package codes.ingram.rcli.app

import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.subcommands

fun main(args: Array<String>) {
  RcliCommand().subcommands(PlayCommand()).main(args)
}
