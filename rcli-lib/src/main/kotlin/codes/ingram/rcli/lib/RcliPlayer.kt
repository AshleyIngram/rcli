package codes.ingram.rcli.lib

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.SystemClock
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.context.BitmapLoader
import codes.ingram.rcli.core.context.DefaultBitmapLoader
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.RenderResult
import codes.ingram.rcli.core.inspect.DocumentInspection
import codes.ingram.rcli.core.inspect.DocumentInspector
import codes.ingram.rcli.core.player.RemoteDocumentDecoder
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter

/**
 * Factory creating a protocol-specific [TerminalFrameEmitter] bound to a target [EmbeddedViewport].
 */
public fun interface FrameEmitterFactory {
  /** Creates a [TerminalFrameEmitter] positioned and configured for [viewport]. */
  public fun create(viewport: EmbeddedViewport): TerminalFrameEmitter
}

/**
 * Public entry point for inspecting, snapshotting, and embedding RemoteCompose `.rc` documents in
 * JVM terminal applications without exposing upstream `remote-core` wiring.
 *
 * Use [standard] for zero-native-dependency ANSI terminals or [custom] to plug in alternative
 * [TerminalProfile] and [TerminalFrameEmitter] implementations.
 */
public class RcliPlayer(
  /** Active [TerminalProfile] used for compatibility checks and rendering. */
  public val profile: TerminalProfile,
  private val emitterFactory: FrameEmitterFactory,
  private val clock: RemoteClock = SystemClock(),
  private val bitmapLoader: BitmapLoader = DefaultBitmapLoader,
) {
  /**
   * Validates and inspects a RemoteCompose `.rc` stream ([bytes]), returning its metadata, named
   * variables, and [codes.ingram.rcli.core.profile.ProfileCompatibilityReport] for [profile].
   *
   * Supports both uncompressed and compressed v8 `.rc` streams.
   *
   * @throws IllegalArgumentException if [bytes] is empty or malformed.
   */
  public fun inspect(bytes: ByteArray): DocumentInspection {
    val document = RemoteDocumentDecoder.decode(bytes, clock)
    return DocumentInspector.inspect(document, profile)
  }

  /**
   * Validates, loads, and measures a RemoteCompose `.rc` stream ([bytes]) at [metrics] and [theme],
   * returning its canonical Tier 2 layout tree dump (or `""` if the document has no root layout
   * component).
   *
   * Uses a no-op [BitmapLoader] so layout inspection never triggers image decoding or I/O.
   *
   * @throws IllegalArgumentException if [bytes] is empty or malformed.
   */
  public fun inspectLayout(
    bytes: ByteArray,
    metrics: TerminalMetrics = TerminalMetrics(columns = 80, rows = 24),
    theme: TerminalTheme = TerminalTheme.UNKNOWN,
  ): String {
    val closeables = mutableListOf<AutoCloseable>()
    val trackingProfile =
      object : TerminalProfile by profile {
        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext =
          profile.createPaintContext(context, metrics, surface).also { pc ->
            if (pc is AutoCloseable) closeables.add(pc)
          }
      }
    return try {
      val docPlayer =
        TerminalDocumentPlayer(
          profile = trackingProfile,
          clock = clock,
          bitmapLoader = NO_OP_BITMAP_LOADER,
        )
      docPlayer.setViewport(metrics)
      docPlayer.setTheme(theme)
      docPlayer.load(bytes)
      docPlayer.renderFrame()
      docPlayer.dumpLayoutTree()
    } finally {
      for (closeable in closeables.asReversed()) {
        runCatching { closeable.close() }
      }
    }
  }

  /**
   * Opens an interactive [EmbeddedRemoteComposeView] bound to [viewport], ready to load documents,
   * receive translated input events, and emit incremental terminal frames.
   */
  public fun openEmbeddedView(
    viewport: EmbeddedViewport,
    initialTheme: TerminalTheme = TerminalTheme.UNKNOWN,
    onHostAction: (HostActionEvent) -> Unit = {},
    onHaptic: (Int) -> Unit = {},
  ): EmbeddedRemoteComposeView =
    EmbeddedRemoteComposeView(
      config =
        EmbeddedViewConfig(
          profile = profile,
          emitterFactory = emitterFactory,
          clock = clock,
          bitmapLoader = bitmapLoader,
          initialTheme = initialTheme,
          onHostAction = onHostAction,
          onHaptic = onHaptic,
        ),
      initialViewport = viewport,
    )

  /**
   * Convenience overload opening an [EmbeddedRemoteComposeView] with default cell pixel metrics at
   * the given cell geometry ([columns], [rows]) and origin ([originCol], [originRow]).
   */
  public fun openEmbeddedView(
    columns: Int,
    rows: Int,
    originCol: Int = 0,
    originRow: Int = 0,
    inlineMode: Boolean = false,
    initialTheme: TerminalTheme = TerminalTheme.UNKNOWN,
    onHostAction: (HostActionEvent) -> Unit = {},
  ): EmbeddedRemoteComposeView =
    openEmbeddedView(
      viewport =
        EmbeddedViewport.of(
          columns = columns,
          rows = rows,
          originCol = originCol,
          originRow = originRow,
          inlineMode = inlineMode,
        ),
      initialTheme = initialTheme,
      onHostAction = onHostAction,
    )

  /**
   * Renders a single headless frame of [bytes] at [metrics] with optional [theme] and named
   * [variables] overrides.
   *
   * @throws IllegalArgumentException if [bytes] is malformed or any entry in [variables] has a
   *   blank name or unsupported value type.
   */
  public fun renderSnapshot(
    bytes: ByteArray,
    metrics: TerminalMetrics,
    theme: TerminalTheme = TerminalTheme.UNKNOWN,
    variables: Map<String, Any> = emptyMap(),
  ): RenderResult {
    val player =
      TerminalDocumentPlayer(profile = profile, clock = clock, bitmapLoader = bitmapLoader)
    player.setViewport(metrics)
    player.setTheme(theme)
    for ((name, value) in variables) {
      player.setVariableOverride(name, value)
    }
    player.load(bytes.copyOf())
    return player.renderFrame()
  }

  /**
   * Renders a single frame of [bytes] and encodes it as a full terminal wire string for [viewport].
   *
   * Any temporary [TerminalFrameEmitter] implementing [AutoCloseable] is closed before returning.
   *
   * @throws IllegalArgumentException if [bytes] is malformed or any entry in [variables] has a
   *   blank name or unsupported value type.
   */
  public fun renderToWire(
    bytes: ByteArray,
    viewport: EmbeddedViewport,
    theme: TerminalTheme = TerminalTheme.UNKNOWN,
    variables: Map<String, Any> = emptyMap(),
  ): String {
    val result =
      renderSnapshot(
        bytes = bytes,
        metrics = viewport.metrics,
        theme = theme,
        variables = variables,
      )
    val emitter = emitterFactory.create(viewport)
    return if (emitter is AutoCloseable) {
      emitter.use { emitter.emitFull(result.frame) }
    } else {
      emitter.emitFull(result.frame)
    }
  }

  /** Creates a [StreamProtocol] bound to this player for stdio or Unix domain socket sessions. */
  public fun createStreamProtocol(
    initialViewport: EmbeddedViewport = EmbeddedViewport.of(columns = 80, rows = 24),
    initialTheme: TerminalTheme = TerminalTheme.UNKNOWN,
    maxFrameBytes: Int = StreamProtocol.DEFAULT_MAX_FRAME_BYTES,
  ): StreamProtocol = StreamProtocol(this, initialViewport, initialTheme, maxFrameBytes)

  internal fun createEmitter(viewport: EmbeddedViewport): TerminalFrameEmitter =
    emitterFactory.create(viewport)

  internal fun openStreamView(
    profile: TerminalProfile,
    viewport: EmbeddedViewport,
    initialTheme: TerminalTheme,
    onHostAction: (HostActionEvent) -> Unit,
  ): EmbeddedRemoteComposeView =
    EmbeddedRemoteComposeView(
      EmbeddedViewConfig(
        profile = profile,
        emitterFactory = emitterFactory,
        clock = if (clock === RemoteClock.SYSTEM) SystemClock() else clock,
        bitmapLoader = bitmapLoader,
        initialTheme = initialTheme,
        onHostAction = onHostAction,
        onHaptic = {},
      ),
      viewport,
    )

  public companion object {
    private val NO_OP_BITMAP_LOADER: BitmapLoader = BitmapLoader { _, _, _, _, _ -> null }

    /**
     * Creates an [RcliPlayer] backed by [StandardTerminalProfile] and [StandardFrameEmitter],
     * aligning emitter capabilities with the profile's declared [AnsiLevel] and underline support.
     */
    public fun standard(
      ansiLevel: AnsiLevel = AnsiLevel.TRUECOLOR,
      useQuadrantCanvas: Boolean = false,
      clock: RemoteClock = SystemClock(),
      bitmapLoader: BitmapLoader = DefaultBitmapLoader,
    ): RcliPlayer {
      val profile =
        StandardTerminalProfile(ansiLevel = ansiLevel, useQuadrantCanvas = useQuadrantCanvas)
      return RcliPlayer(
        profile = profile,
        emitterFactory =
          FrameEmitterFactory { viewport ->
            StandardFrameEmitter(
              ansiLevel = profile.capabilities.ansiLevel,
              originCol = viewport.originCol,
              originRow = viewport.originRow,
              inlineMode = viewport.inlineMode,
              extendedUnderlines = profile.capabilities.extendedUnderlines,
            )
          },
        clock = clock,
        bitmapLoader = bitmapLoader,
      )
    }

    /** Creates an [RcliPlayer] backed by a custom [profile] and matching [emitterFactory]. */
    public fun custom(
      profile: TerminalProfile,
      emitterFactory: FrameEmitterFactory,
      clock: RemoteClock = SystemClock(),
      bitmapLoader: BitmapLoader = DefaultBitmapLoader,
    ): RcliPlayer =
      RcliPlayer(
        profile = profile,
        emitterFactory = emitterFactory,
        clock = clock,
        bitmapLoader = bitmapLoader,
      )
  }
}
