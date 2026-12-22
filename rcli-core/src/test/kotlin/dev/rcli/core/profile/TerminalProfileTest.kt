package dev.rcli.core.profile

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TerminalProfileTest {
  @Test
  fun compatibilityReportCountsDistinctOpcodesAndDetectsUnsupportedOrApproximated() {
    val fullReport =
      ProfileCompatibilityReport(
        profileId = "kitty",
        apiLevel = 8,
        declaredProfiles = 0,
        totalOperations = 12,
        diagnostics =
          listOf(
            OpcodeDiagnostic(opcode = 42, name = "DRAW_RECT", SupportLevel.SUPPORTED, count = 7),
            OpcodeDiagnostic(opcode = 239, name = "CORE_TEXT", SupportLevel.SUPPORTED, count = 5),
          ),
      )
    assertThat(fullReport.supportedOpcodeCount).isEqualTo(2)
    assertThat(fullReport.approximatedOpcodeCount).isEqualTo(0)
    assertThat(fullReport.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(fullReport.isFullySupported).isTrue()

    // Negative control: any approximated or unsupported entry sets isFullySupported to false.
    val degradedReport =
      ProfileCompatibilityReport(
        profileId = "standard",
        apiLevel = 8,
        declaredProfiles = 0,
        totalOperations = 10,
        diagnostics =
          listOf(
            OpcodeDiagnostic(opcode = 239, name = "CORE_TEXT", SupportLevel.SUPPORTED, count = 4),
            OpcodeDiagnostic(
              opcode = 51,
              name = "DRAW_ROUND_RECT",
              SupportLevel.APPROXIMATED,
              count = 4,
              note = "Box-drawing fallback",
            ),
            OpcodeDiagnostic(
              opcode = 110,
              name = "DRAW_MESH_3D",
              SupportLevel.UNSUPPORTED,
              count = 2,
            ),
          ),
      )
    assertThat(degradedReport.supportedOpcodeCount).isEqualTo(1)
    assertThat(degradedReport.approximatedOpcodeCount).isEqualTo(1)
    assertThat(degradedReport.unsupportedOpcodeCount).isEqualTo(1)
    assertThat(degradedReport.isFullySupported).isFalse()
  }

  @Test
  fun rejectsBlankIdentifiersAndNegativeCounts() {
    assertFailsWith<IllegalArgumentException> {
      OpcodeDiagnostic(opcode = 42, name = " ", SupportLevel.SUPPORTED, count = 1)
    }
    assertFailsWith<IllegalArgumentException> {
      OpcodeDiagnostic(opcode = 42, name = "DRAW_RECT", SupportLevel.SUPPORTED, count = -1)
    }
    assertFailsWith<IllegalArgumentException> {
      ProfileCompatibilityReport(
        profileId = "",
        apiLevel = 8,
        declaredProfiles = 0,
        totalOperations = 0,
        diagnostics = emptyList(),
      )
    }
    assertFailsWith<IllegalArgumentException> {
      ProfileCompatibilityReport(
        profileId = "standard",
        apiLevel = 8,
        declaredProfiles = 0,
        totalOperations = -1,
        diagnostics = emptyList(),
      )
    }
  }
}
