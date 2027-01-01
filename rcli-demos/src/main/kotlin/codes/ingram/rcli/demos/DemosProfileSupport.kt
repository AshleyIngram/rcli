package codes.ingram.rcli.demos

import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.kitty.KittyFrameEmitter
import codes.ingram.rcli.kitty.KittyFrameEmitterConfig
import codes.ingram.rcli.kitty.KittyTerminalProfile
import codes.ingram.rcli.tty.TerminalCapabilities
import codes.ingram.rcli.tty.TerminalRenderer
import codes.ingram.rcli.tty.TerminalRendererFactory
import codes.ingram.rcli.tty.TerminalSessionMode

/** Profile selection strategy for `:rcli-demos` startup (`--profile auto|standard|kitty`). */
internal enum class DemosProfileMode {
  AUTO,
  STANDARD,
  KITTY,
}

/**
 * Profile auto-detection and live Standard ↔ Kitty renderer factories for `:rcli-demos`.
 *
 * Matches [KittyTerminalProfile] and [KittyFrameEmitter] protocol options to probed
 * [TerminalCapabilities] while allowing explicit `--profile` overrides and live `p` toggling.
 */
internal object DemosProfileSupport {
  /** Builds a [TerminalRendererFactory] honoring [mode] for detected [TerminalCapabilities]. */
  fun rendererFactory(mode: DemosProfileMode): TerminalRendererFactory =
    TerminalRendererFactory { capabilities, sessionMode ->
      when (mode) {
        DemosProfileMode.AUTO ->
          if (capabilities.supportsKittyProfile) {
            createKittyRenderer(capabilities, sessionMode)
          } else {
            createStandardRenderer(capabilities, sessionMode)
          }
        DemosProfileMode.STANDARD -> createStandardRenderer(capabilities, sessionMode)
        DemosProfileMode.KITTY -> createKittyRenderer(capabilities, sessionMode)
      }
    }

  /** Returns `true` when [profile] represents the Kitty Hybrid terminal profile. */
  fun isKittyProfile(profile: TerminalProfile?): Boolean =
    profile is KittyTerminalProfile || profile?.id == KittyTerminalProfile.PROFILE_ID

  /**
   * Creates the opposite renderer for a live `p` profile toggle (Kitty → Standard, or Standard →
   * Kitty), configured for [capabilities] and [mode].
   */
  fun toggledRenderer(
    currentProfile: TerminalProfile?,
    capabilities: TerminalCapabilities,
    mode: TerminalSessionMode = TerminalSessionMode.Fullscreen,
  ): TerminalRenderer =
    if (isKittyProfile(currentProfile)) {
      createStandardRenderer(capabilities, mode)
    } else {
      createKittyRenderer(capabilities, mode)
    }

  /** Creates a Standard ANSI renderer matched to [capabilities] and [mode]. */
  fun createStandardRenderer(
    capabilities: TerminalCapabilities,
    mode: TerminalSessionMode = TerminalSessionMode.Fullscreen,
  ): TerminalRenderer = TerminalRendererFactory.STANDARD.create(capabilities, mode)

  /** Creates a Kitty Hybrid renderer matched to [capabilities] and [mode]. */
  fun createKittyRenderer(
    capabilities: TerminalCapabilities,
    mode: TerminalSessionMode = TerminalSessionMode.Fullscreen,
  ): TerminalRenderer {
    val profile =
      KittyTerminalProfile(
        ansiLevel = capabilities.ansiLevel,
        variableTextSizing = capabilities.supportsVariableTextSizing,
        allowFractionalTextSizing = capabilities.kittyTextSizingScale,
        synchronizedOutput = capabilities.synchronizedOutput,
        extendedUnderlines = true,
        themeEvents = capabilities.themeEvents,
        extendedKeyboard = capabilities.kittyKeyboard,
      )
    val emitter =
      KittyFrameEmitter(
        KittyFrameEmitterConfig(
          ansiLevel = profile.ansiLevel,
          originCol = mode.originCol,
          originRow = 0,
          inlineMode = mode is TerminalSessionMode.Inline,
          extendedUnderlines = profile.extendedUnderlines,
          synchronizedOutput = profile.synchronizedOutput,
          variableTextSizing = profile.variableTextSizing,
          allowFractionalTextSizing = profile.allowFractionalTextSizing,
          tmuxPassthrough = capabilities.tmuxPassthrough,
          useUnicodePlaceholders = capabilities.tmuxPassthrough,
        ),
      )
    return TerminalRenderer(profile, emitter)
  }
}
