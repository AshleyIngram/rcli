package dev.rcli.core.profile

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import dev.rcli.core.surface.TerminalMetrics
import dev.rcli.core.surface.TerminalSurfaceWriter

/** Fidelity level for a single RemoteCompose operation under a [TerminalProfile]. */
public enum class SupportLevel {
  /** Operation is rendered with full fidelity for the target terminal profile. */
  SUPPORTED,

  /**
   * Operation uses a documented, deterministic terminal fallback (e.g., Braille or box-drawing).
   */
  APPROXIMATED,

  /** Operation is parsed safely without desync, but has no visual/side-effect rendering. */
  UNSUPPORTED,
}

/** Color depth supported by the target terminal. */
public enum class AnsiLevel {
  NONE,
  ANSI16,
  ANSI256,
  TRUECOLOR,
}

/** Terminal color palette polarity (mapped to RemoteCompose `Theme.LIGHT` / `Theme.DARK`). */
public enum class TerminalTheme {
  UNKNOWN,
  LIGHT,
  DARK,
}

/** Kitty-specific terminal protocol capabilities. */
public data class KittyCapabilities(
  public val graphics: Boolean = false,
  public val keyboard: Boolean = false,
  public val textSizingScale: Boolean = false,
  public val textSizingWidth: Boolean = false,
  public val underline: Boolean = false,
  public val unicodePlaceholders: Boolean = false,
) {
  public companion object {
    public val NONE: KittyCapabilities = KittyCapabilities()
  }
}

/** Runtime capabilities negotiated with or assumed by a [TerminalProfile]. */
public data class ProfileCapabilities(
  public val ansiLevel: AnsiLevel,
  public val synchronizedOutput: Boolean = false,
  public val themeEvents: Boolean = false,
  public val kitty: KittyCapabilities = KittyCapabilities.NONE,
)

/** Per-opcode compatibility entry produced when inspecting a document against a profile. */
public data class OpcodeDiagnostic(
  public val opcode: Int,
  public val name: String,
  public val supportLevel: SupportLevel,
  public val count: Int,
  public val note: String? = null,
) {
  init {
    require(name.isNotBlank()) { "opcode name must not be blank" }
    require(count >= 0) { "count must be >= 0, was $count" }
  }
}

/** Summary of how well a RemoteCompose document maps onto a given [TerminalProfile]. */
public data class ProfileCompatibilityReport(
  public val profileId: String,
  public val apiLevel: Int,
  public val declaredProfiles: Int,
  public val totalOperations: Int,
  public val diagnostics: List<OpcodeDiagnostic>,
) {
  init {
    require(profileId.isNotBlank()) { "profileId must not be blank" }
    require(totalOperations >= 0) { "totalOperations must be >= 0, was $totalOperations" }
  }

  /** Number of distinct opcode entries in [diagnostics] classified as [SupportLevel.SUPPORTED]. */
  public val supportedOpcodeCount: Int
    get() = diagnostics.count { it.supportLevel == SupportLevel.SUPPORTED }

  /**
   * Number of distinct opcode entries in [diagnostics] classified as [SupportLevel.APPROXIMATED].
   */
  public val approximatedOpcodeCount: Int
    get() = diagnostics.count { it.supportLevel == SupportLevel.APPROXIMATED }

  /**
   * Number of distinct opcode entries in [diagnostics] classified as [SupportLevel.UNSUPPORTED].
   */
  public val unsupportedOpcodeCount: Int
    get() = diagnostics.count { it.supportLevel == SupportLevel.UNSUPPORTED }

  /** True when every distinct opcode entry in [diagnostics] is [SupportLevel.SUPPORTED]. */
  public val isFullySupported: Boolean
    get() = approximatedOpcodeCount == 0 && unsupportedOpcodeCount == 0
}

/**
 * Capability and rendering contract for a terminal target (e.g., Standard ANSI vs. Kitty Hybrid).
 */
public interface TerminalProfile {
  /**
   * Stable identifier for CLI flags, reports, and IPC negotiation (e.g., `"standard"`, `"kitty"`).
   */
  public val id: String

  /** Terminal protocol capabilities enabled for this profile. */
  public val capabilities: ProfileCapabilities

  /** Returns the explicit [SupportLevel] classification for wire protocol [opcode]. */
  public fun opcodeSupport(opcode: Int): SupportLevel

  /** Creates a [PaintContext] that renders [context] onto [surface] using [metrics]. */
  public fun createPaintContext(
    context: RemoteContext,
    metrics: TerminalMetrics,
    surface: TerminalSurfaceWriter,
  ): PaintContext
}
