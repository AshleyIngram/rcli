package codes.ingram.rcli.core.profile

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TerminalProfileTest {
  @Test
  fun compatibilityReport_mixedSupportLevels_countsDistinctAndEvaluatesFull() {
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

    // Independent negative control 1: APPROXIMATED only (unsupported == 0) -> not fully supported.
    val approximatedOnly =
      ProfileCompatibilityReport(
        profileId = "standard",
        apiLevel = 8,
        declaredProfiles = 0,
        totalOperations = 8,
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
          ),
      )
    assertThat(approximatedOnly.approximatedOpcodeCount).isEqualTo(1)
    assertThat(approximatedOnly.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(approximatedOnly.isFullySupported).isFalse()

    // Independent negative control 2: UNSUPPORTED only (approximated == 0) -> not fully supported.
    val unsupportedOnly =
      ProfileCompatibilityReport(
        profileId = "standard",
        apiLevel = 8,
        declaredProfiles = 0,
        totalOperations = 6,
        diagnostics =
          listOf(
            OpcodeDiagnostic(opcode = 239, name = "CORE_TEXT", SupportLevel.SUPPORTED, count = 4),
            OpcodeDiagnostic(
              opcode = 110,
              name = "DRAW_MESH_3D",
              SupportLevel.UNSUPPORTED,
              count = 2,
            ),
          ),
      )
    assertThat(unsupportedOnly.approximatedOpcodeCount).isEqualTo(0)
    assertThat(unsupportedOnly.unsupportedOpcodeCount).isEqualTo(1)
    assertThat(unsupportedOnly.isFullySupported).isFalse()
  }

  @Test
  fun compatibilityReport_invalidFieldsOrDuplicates_throwsIllegalArgument() {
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
        apiLevel = -1,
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
    assertFailsWith<IllegalArgumentException> {
      ProfileCompatibilityReport(
        profileId = "standard",
        apiLevel = 8,
        declaredProfiles = 0,
        totalOperations = 2,
        diagnostics =
          listOf(
            OpcodeDiagnostic(opcode = 42, name = "DRAW_RECT", SupportLevel.SUPPORTED, count = 1),
            OpcodeDiagnostic(opcode = 42, name = "DRAW_RECT", SupportLevel.APPROXIMATED, count = 1),
          ),
      )
    }
  }
}
