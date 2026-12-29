package codes.ingram.rcli.app

import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.lib.RcliTerminalApp
import codes.ingram.rcli.lib.RcliTerminalAppConfig
import codes.ingram.rcli.tty.TerminalBackend
import codes.ingram.rcli.tty.TerminalCapabilities
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.choice
import java.io.IOException
import kotlinx.coroutines.runBlocking

/**
 * Interactive built-in demo subcommand (`rcli demo <dashboard|form|chart>`) running sample
 * RemoteCompose TUI documents via [RcliTerminalApp].
 */
public class DemoCommand(
  private val backendProvider: () -> TerminalBackend? = { null },
  private val capabilitiesOverride: TerminalCapabilities? = null,
) : CliktCommand(name = "demo") {
  private val demoName: String by
    argument(name = "demo", help = "Built-in demo name (dashboard, form, or chart)")
      .choice("dashboard", "form", "chart", ignoreCase = true)

  private val profileName: String by
    option("--profile", help = "Terminal profile (auto, standard, or kitty)")
      .choice("auto", "standard", "kitty", ignoreCase = true)
      .default("auto")

  private val themeName: String by
    option("--theme", help = "Terminal color theme (auto, light, or dark)")
      .choice("auto", "light", "dark", ignoreCase = true)
      .default("auto")

  private val inline: Boolean by
    option("--inline", help = "Render inline at the current cursor instead of alternate screen")
      .flag()

  override fun help(context: Context): String =
    "Run a built-in RemoteCompose TUI demo (dashboard, form, or chart)."

  override fun run() {
    val bytes = DemoDocuments.build(demoName)
    val config =
      RcliTerminalAppConfig(
        mode = resolveSessionMode(inline = inline, rows = null),
        rendererFactory = createInteractiveRendererFactory(profileChoice = profileName),
        capabilities = capabilitiesOverride,
        initialTheme = resolveOptionalTheme(themeName),
      )
    try {
      RcliTerminalApp(config = config, backend = backendProvider()).use { app ->
        runBlocking {
          app.run(
            initialDocument = bytes,
            onHostAction = { event -> handleDemoAction(event, app) },
            onKeyIntercept = { key -> handleInteractiveKey(key, app) },
          )
        }
      }
    } catch (e: IOException) {
      throw cliError(
        message =
          "Terminal I/O error running demo '$demoName': ${e.message ?: e.javaClass.simpleName}",
        cause = e,
      )
    }
  }
}

private fun handleDemoAction(event: HostActionEvent, app: RcliTerminalApp) {
  if (event !is HostActionEvent.IdAction) return
  when (event.id) {
    DemoDocuments.ACTION_SUBMIT_FORM -> app.setVariableOverride("formStatus", "Submitted!")
    DemoDocuments.ACTION_RESET_FORM ->
      app.setVariableOverride("formStatus", "Tab to focus, Enter to submit")
  }
}
