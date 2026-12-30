package codes.ingram.rcli.demos

import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.SystemClock
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.catalog.DemoNode
import codes.ingram.rcli.demos.menu.DemoMenuDocumentBuilder
import codes.ingram.rcli.demos.navigation.DemoKeyBindings
import codes.ingram.rcli.demos.navigation.DemoMenuActions
import codes.ingram.rcli.demos.navigation.DemoNavigator
import codes.ingram.rcli.demos.navigation.DemoScreen
import codes.ingram.rcli.demos.navigation.NavIntent
import codes.ingram.rcli.demos.navigation.NavigationState
import codes.ingram.rcli.lib.RcliTerminalApp
import codes.ingram.rcli.lib.RcliTerminalAppConfig
import codes.ingram.rcli.tty.TerminalBackend
import codes.ingram.rcli.tty.TerminalSessionMode
import java.io.PrintStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Interactive terminal runner wiring [DemoCatalog], [DemoNavigator], and [DemoMenuDocumentBuilder]
 * into `:rcli-lib`'s [RcliTerminalApp].
 */
internal class DemosRunner(
  private val catalog: DemoCatalog = DemoCatalog.default,
  private val backend: TerminalBackend? = null,
  private val baseConfig: RcliTerminalAppConfig = RcliTerminalAppConfig(),
  private val clock: RemoteClock = SystemClock(),
  private val pollDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val out: PrintStream = System.out,
  private val err: PrintStream = System.err,
) {
  /** Parses [args] and runs the interactive demo browser, returning a process exit code. */
  suspend fun run(args: Array<String>): Int =
    when (val parsed = DemosCliArgs.parse(args)) {
      is DemosParseResult.Error -> {
        err.println("Error: ${parsed.message}")
        err.println("Run with --help for usage.")
        EXIT_USAGE
      }
      is DemosParseResult.Success -> {
        when {
          parsed.options.showHelp -> {
            out.println(DemosCliArgs.usageText())
            EXIT_OK
          }
          parsed.options.listDemos -> {
            out.println(formatCatalogList())
            EXIT_OK
          }
          else -> run(parsed.options)
        }
      }
    }

  /** Runs the interactive demo browser with pre-parsed [options], returning a process exit code. */
  suspend fun run(options: DemosOptions): Int {
    val navigator = DemoNavigator(catalog)
    val initialState = resolveInitialState(navigator, options.demoId) ?: return EXIT_USAGE
    val appConfig =
      baseConfig.copy(
        mode = TerminalSessionMode.Fullscreen,
        rendererFactory = DemosProfileSupport.rendererFactory(options.profile),
        initialTheme = options.theme ?: baseConfig.initialTheme,
      )
    val initialRows =
      backend?.size()?.rows?.takeIf { it > 0 } ?: DemoMenuDocumentBuilder.DEFAULT_ROWS
    val initialDoc = buildDocument(navigator, initialState, initialRows)
    val controller = SessionController(navigator, initialState, initialRows)

    RcliTerminalApp(
        config = appConfig,
        backend = backend,
        clock = clock,
        pollDispatcher = pollDispatcher,
      )
      .use { app ->
        app.run(
          initialDocument = initialDoc,
          onHostAction = { event ->
            DemoMenuActions.intentFor(event)?.let { controller.applyIntent(app, it) }
          },
          onKeyIntercept = { event -> controller.handleKey(app, event) },
        )
      }
    return EXIT_OK
  }

  private fun formatCatalogList(): String = buildString {
    append("Available demos (${catalog.allDemos().size}):")
    fun appendNode(node: DemoNode, depth: Int) {
      val indent = "  ".repeat(depth)
      when (node) {
        is DemoNode.Category -> {
          append('\n').append(indent).append(node.id).append(" — ").append(node.title)
          append(" [category, ").append(node.totalDemoCount).append("]")
          for (child in node.children) appendNode(child, depth + 1)
        }
        is DemoNode.DemoEntry -> {
          append('\n').append(indent).append(node.id).append(" — ").append(node.title)
        }
      }
    }
    for (child in catalog.root.children) appendNode(child, depth = 1)
  }

  private fun resolveInitialState(navigator: DemoNavigator, demoId: String?): NavigationState? {
    if (demoId == null) return navigator.initialState()
    val state = navigator.stateFor(demoId)
    if (state == null) {
      val categories = catalog.root.children.joinToString(", ") { it.id }
      err.println("Error: Unknown demo or category ID '$demoId'.")
      err.println("Top-level categories: $categories")
      err.println("Run with --list to see all IDs, or --help for usage.")
    }
    return state
  }

  private class SessionController(
    private val navigator: DemoNavigator,
    initialState: NavigationState,
    private val fallbackRows: Int,
  ) {
    private val stateLock = Any()
    private var currentState: NavigationState = initialState

    fun handleKey(app: RcliTerminalApp, event: TerminalInputEvent.Key): Boolean {
      val textInputActive = app.isTextInputActive
      val screen = synchronized(stateLock) { navigator.screenOf(currentState) }
      val navIntent = DemoKeyBindings.intentFor(event, screen, textInputActive)
      if (navIntent != null) {
        applyIntent(app, navIntent)
        return true
      }
      if (!textInputActive && isUnmodifiedCharKey(event, KEY_T_LOWER, KEY_T_UPPER)) {
        val nextTheme =
          if (app.currentTheme == TerminalTheme.DARK) TerminalTheme.LIGHT else TerminalTheme.DARK
        app.setTheme(nextTheme)
        return true
      }
      if (!textInputActive && isUnmodifiedCharKey(event, KEY_P_LOWER, KEY_P_UPPER)) {
        val nextRenderer =
          DemosProfileSupport.toggledRenderer(
            currentProfile = app.currentProfile,
            capabilities = app.currentCapabilities,
            mode = TerminalSessionMode.Fullscreen,
          )
        app.swapProfile(nextRenderer.profile, nextRenderer.emitter, nextRenderer.targetFps)
        return true
      }
      return false
    }

    fun applyIntent(app: RcliTerminalApp, intent: NavIntent) {
      val rows = app.currentMetrics?.rows?.takeIf { it > 0 } ?: fallbackRows
      var nextDoc: ByteArray? = null
      var shouldQuit = false
      synchronized(stateLock) {
        val nextState = navigator.reduce(currentState, intent)
        if (nextState === currentState) return
        currentState = nextState
        shouldQuit = nextState.isQuitRequested
        if (!shouldQuit) {
          nextDoc = buildDocument(navigator, nextState, rows)
        }
      }
      if (shouldQuit) {
        app.stop()
      } else {
        nextDoc?.let(app::setDocument)
      }
    }
  }

  companion object {
    const val EXIT_OK: Int = 0
    const val EXIT_USAGE: Int = 2

    private val KEY_T_LOWER = KeyCode.Char('t'.code)
    private val KEY_T_UPPER = KeyCode.Char('T'.code)
    private val KEY_P_LOWER = KeyCode.Char('p'.code)
    private val KEY_P_UPPER = KeyCode.Char('P'.code)

    private fun isUnmodifiedCharKey(
      event: TerminalInputEvent.Key,
      lower: KeyCode.Char,
      upper: KeyCode.Char,
    ): Boolean {
      if (event.type != KeyEventType.PRESS) return false
      if (event.modifiers.ctrl || event.modifiers.alt || event.modifiers.meta) return false
      return event.code == lower || event.code == upper
    }

    private fun buildDocument(
      navigator: DemoNavigator,
      state: NavigationState,
      viewportRows: Int,
    ): ByteArray =
      when (val screen = navigator.screenOf(state)) {
        is DemoScreen.Menu -> DemoMenuDocumentBuilder.build(screen, viewportRows)
        is DemoScreen.Demo -> screen.entry.buildDocument()
      }
  }
}
