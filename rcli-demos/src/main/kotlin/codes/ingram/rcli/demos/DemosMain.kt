package codes.ingram.rcli.demos

import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

/** CLI entry point for `:rcli-demos` (`./gradlew :rcli-demos:run --args="[OPTIONS]"`). */
fun main(args: Array<String>) {
  val exitCode = runBlocking { DemosRunner().run(args) }
  if (exitCode != DemosRunner.EXIT_OK) {
    exitProcess(exitCode)
  }
}
