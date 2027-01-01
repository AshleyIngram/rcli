package codes.ingram.rcli.conformance.schema

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.kitty.KittyTerminalProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SchemaAuditTest {
  @Test
  fun audit_standardProfileAgainstLiveSchemaAndRuntime_passesAllSchemaAndRuntimeOpcodes() {
    val profile = StandardTerminalProfile()
    val result = SchemaAuditor.audit(profile)

    assertThat(result.passed).isTrue()
    assertThat(result.profileId).isEqualTo(StandardTerminalProfile.PROFILE_ID)
    assertThat(result.schemaApiLevel).isEqualTo(8)
    assertThat(result.runtimeApiLevel).isEqualTo(8)
    assertThat(result.schemaOpcodeCount).isEqualTo(174)
    assertThat(result.runtimeOpcodeCount).isEqualTo(184)
    assertThat(result.classifiedOpcodeCount).isEqualTo(184)
    assertThat(result.missingFromRuntime).isEmpty()
    assertThat(result.missingSchemaOpcodes).isEmpty()
    assertThat(result.missingRuntimeOpcodes).isEmpty()
    assertThat(result.staleClassifiedOpcodes).isEmpty()
    assertThat(result.mismatchedSupportOpcodes).isEmpty()

    assertThat(result.countsBySupportLevel)
      .containsExactly(
        SupportLevel.SUPPORTED,
        113,
        SupportLevel.APPROXIMATED,
        49,
        SupportLevel.UNSUPPORTED,
        22,
      )
    assertThat(result.schemaCountsBySupportLevel)
      .containsExactly(
        SupportLevel.SUPPORTED,
        113,
        SupportLevel.APPROXIMATED,
        49,
        SupportLevel.UNSUPPORTED,
        12,
      )

    for (unregistered in listOf(-1, 255, 9999)) {
      assertThat(profile.opcodeSupport(unregistered)).isEqualTo(SupportLevel.UNSUPPORTED)
    }

    val summary = result.formatSummary()
    assertThat(summary).contains("[PASS]")
    assertThat(summary).contains("runtimeCounts=(113/49/22)")
    assertThat(summary).contains("schemaCounts=(113/49/12)")
  }

  @Test
  fun audit_standardProfileAllConfigurationVariants_passesConsistently() {
    val schema = OperationsSchemaLoader.load()
    val runtimeApiLevel = CoreDocument.getDocumentApiLevel()
    val knownRuntimeOpcodes = SchemaAuditor.loadKnownRuntimeOpcodes(runtimeApiLevel)

    for (ansiLevel in AnsiLevel.entries) {
      for (useQuadrantCanvas in listOf(false, true)) {
        val profile =
          StandardTerminalProfile(ansiLevel = ansiLevel, useQuadrantCanvas = useQuadrantCanvas)
        val result =
          SchemaAuditor.audit(
            profile = profile,
            schema = schema,
            runtimeApiLevel = runtimeApiLevel,
            knownRuntimeOpcodes = knownRuntimeOpcodes,
          )
        assertThat(result.passed).isTrue()
        assertThat(result.classifiedOpcodeCount).isEqualTo(184)
        assertThat(result.countsBySupportLevel[SupportLevel.SUPPORTED]).isEqualTo(113)
        assertThat(result.countsBySupportLevel[SupportLevel.APPROXIMATED]).isEqualTo(49)
        assertThat(result.countsBySupportLevel[SupportLevel.UNSUPPORTED]).isEqualTo(22)
      }
    }
  }

  @Test
  fun audit_kittyProfileAgainstLiveSchemaAndRuntime_passesAllSchemaAndRuntimeOpcodes() {
    val profile = KittyTerminalProfile()
    val result = SchemaAuditor.audit(profile)

    assertThat(result.passed).isTrue()
    assertThat(result.profileId).isEqualTo(KittyTerminalProfile.PROFILE_ID)
    assertThat(result.schemaApiLevel).isEqualTo(8)
    assertThat(result.runtimeApiLevel).isEqualTo(8)
    assertThat(result.schemaOpcodeCount).isEqualTo(174)
    assertThat(result.runtimeOpcodeCount).isEqualTo(184)
    assertThat(result.classifiedOpcodeCount).isEqualTo(184)
    assertThat(result.missingFromRuntime).isEmpty()
    assertThat(result.missingSchemaOpcodes).isEmpty()
    assertThat(result.missingRuntimeOpcodes).isEmpty()
    assertThat(result.staleClassifiedOpcodes).isEmpty()
    assertThat(result.mismatchedSupportOpcodes).isEmpty()

    assertThat(result.countsBySupportLevel)
      .containsExactly(
        SupportLevel.SUPPORTED,
        165,
        SupportLevel.APPROXIMATED,
        3,
        SupportLevel.UNSUPPORTED,
        16,
      )
    assertThat(result.schemaCountsBySupportLevel)
      .containsExactly(
        SupportLevel.SUPPORTED,
        165,
        SupportLevel.APPROXIMATED,
        3,
        SupportLevel.UNSUPPORTED,
        6,
      )

    for (unregistered in listOf(-1, 255, 9999)) {
      assertThat(profile.opcodeSupport(unregistered)).isEqualTo(SupportLevel.UNSUPPORTED)
    }

    val summary = result.formatSummary()
    assertThat(summary).contains("[PASS]")
    assertThat(summary).contains("profile='kitty'")
    assertThat(summary).contains("runtimeCounts=(165/3/16)")
    assertThat(summary).contains("schemaCounts=(165/3/6)")
  }

  @Test
  fun audit_kittyProfileAllConfigurationVariants_passesConsistently() {
    val schema = OperationsSchemaLoader.load()
    val runtimeApiLevel = CoreDocument.getDocumentApiLevel()
    val knownRuntimeOpcodes = SchemaAuditor.loadKnownRuntimeOpcodes(runtimeApiLevel)

    for (ansiLevel in AnsiLevel.entries) {
      for (variableTextSizing in listOf(false, true)) {
        for (allowFractionalTextSizing in listOf(false, true)) {
          val profile =
            KittyTerminalProfile(
              ansiLevel = ansiLevel,
              variableTextSizing = variableTextSizing,
              allowFractionalTextSizing = allowFractionalTextSizing,
            )
          val result =
            SchemaAuditor.audit(
              profile = profile,
              schema = schema,
              runtimeApiLevel = runtimeApiLevel,
              knownRuntimeOpcodes = knownRuntimeOpcodes,
            )
          assertThat(result.passed).isTrue()
          assertThat(result.classifiedOpcodeCount).isEqualTo(184)
          assertThat(result.countsBySupportLevel[SupportLevel.SUPPORTED]).isEqualTo(165)
          assertThat(result.countsBySupportLevel[SupportLevel.APPROXIMATED]).isEqualTo(3)
          assertThat(result.countsBySupportLevel[SupportLevel.UNSUPPORTED]).isEqualTo(16)
        }
      }
    }
  }

  @Test
  fun audit_missingSchemaAndExperimentalRuntimeOpcodes_failsWithMissingIds() {
    val profile = StandardTerminalProfile()
    val incompleteMap =
      LinkedHashMap(profile.classifiedOpcodes).apply {
        remove(Operations.CORE_TEXT)
        remove(Operations.DRAW_MESH_3D)
      }

    val result = SchemaAuditor.audit(profile = profile, classifiedOpcodes = incompleteMap)

    assertThat(result.passed).isFalse()
    assertThat(result.missingSchemaOpcodes).containsExactly(Operations.CORE_TEXT)
    assertThat(result.missingRuntimeOpcodes)
      .containsExactlyElementsIn(listOf(Operations.DRAW_MESH_3D, Operations.CORE_TEXT).sorted())
      .inOrder()
    assertThat(result.staleClassifiedOpcodes).isEmpty()
    assertThat(result.mismatchedSupportOpcodes).isEmpty()
    assertThat(result.formatSummary()).contains("[FAIL]")
    assertThat(result.formatSummary()).contains("missingSchemaOpcodes")
    assertThat(result.formatSummary()).contains("missingRuntimeOpcodes")
  }

  @Test
  fun audit_staleUnknownClassifiedOpcode_failsWithStaleIds() {
    val profile = StandardTerminalProfile()
    val bogusOpcode = 999
    val withStaleMap =
      LinkedHashMap(profile.classifiedOpcodes).apply { put(bogusOpcode, SupportLevel.UNSUPPORTED) }

    val result = SchemaAuditor.audit(profile = profile, classifiedOpcodes = withStaleMap)

    assertThat(result.passed).isFalse()
    assertThat(result.staleClassifiedOpcodes).containsExactly(bogusOpcode)
    assertThat(result.missingSchemaOpcodes).isEmpty()
    assertThat(result.missingRuntimeOpcodes).isEmpty()
    assertThat(result.formatSummary()).contains("staleClassifiedOpcodes=[999]")
  }

  @Test
  fun audit_apiLevelMismatchAndSupportDisagreement_failsAudit() {
    val baseProfile = StandardTerminalProfile()
    val apiMismatch =
      SchemaAuditor.audit(
        profile = baseProfile,
        classifiedOpcodes = baseProfile.classifiedOpcodes,
        runtimeApiLevel = 7,
        knownRuntimeOpcodes = SchemaAuditor.loadKnownRuntimeOpcodes(8),
      )
    assertThat(apiMismatch.passed).isFalse()
    assertThat(apiMismatch.schemaApiLevel).isEqualTo(8)
    assertThat(apiMismatch.runtimeApiLevel).isEqualTo(7)
    assertThat(apiMismatch.formatSummary()).contains("apiLevelMismatch(schema=8, runtime=7)")

    val disagreeingProfile =
      object : TerminalProfile by baseProfile {
        override fun opcodeSupport(opcode: Int): SupportLevel =
          if (opcode == Operations.HEADER) SupportLevel.UNSUPPORTED
          else baseProfile.opcodeSupport(opcode)
      }
    val disagreement =
      SchemaAuditor.audit(
        profile = disagreeingProfile,
        classifiedOpcodes = baseProfile.classifiedOpcodes,
      )
    assertThat(disagreement.passed).isFalse()
    assertThat(disagreement.mismatchedSupportOpcodes).containsExactly(Operations.HEADER)
    assertThat(disagreement.formatSummary())
      .contains("mismatchedSupportOpcodes=[${Operations.HEADER}]")
  }

  @Test
  fun audit_schemaOpcodeAbsentFromRuntime_failsWithMissingFromRuntime() {
    val profile = StandardTerminalProfile()
    val liveSchema = OperationsSchemaLoader.load()
    val futureOpcode = 998
    val extendedSchema =
      liveSchema.copy(
        operations =
          liveSchema.operations +
            OperationSchemaEntry(id = futureOpcode, name = "FutureOp", category = "Experimental"),
      )

    val result = SchemaAuditor.audit(profile = profile, schema = extendedSchema)

    assertThat(result.passed).isFalse()
    assertThat(result.missingFromRuntime).containsExactly(futureOpcode)
    assertThat(result.missingSchemaOpcodes).containsExactly(futureOpcode)
    assertThat(result.missingRuntimeOpcodes).isEmpty()
    assertThat(result.formatSummary()).contains("missingFromRuntime=[998]")
  }

  @Test
  fun audit_duplicateSchemaOpcodeIds_throwsIllegalArgument() {
    val profile = StandardTerminalProfile()
    val liveSchema = OperationsSchemaLoader.load()
    val duplicateSchema =
      liveSchema.copy(operations = liveSchema.operations + liveSchema.operations.first())

    val ex =
      assertThrows(IllegalArgumentException::class.java) {
        SchemaAuditor.audit(profile = profile, schema = duplicateSchema)
      }
    assertThat(ex.message).contains("duplicate opcode IDs")
  }

  @Test
  fun audit_emptySchemaOrEmptyRuntimeOpcodes_throwsIllegalArgument() {
    val profile = StandardTerminalProfile()
    val liveSchema = OperationsSchemaLoader.load()
    val emptySchema = liveSchema.copy(operations = emptyList())

    assertThrows(IllegalArgumentException::class.java) {
      SchemaAuditor.audit(
        profile = profile,
        classifiedOpcodes = emptyMap(),
        schema = emptySchema,
        knownRuntimeOpcodes = emptySet(),
      )
    }
    assertThrows(IllegalArgumentException::class.java) {
      SchemaAuditor.audit(profile = profile, schema = emptySchema)
    }
    assertThrows(IllegalArgumentException::class.java) {
      SchemaAuditor.audit(profile = profile, knownRuntimeOpcodes = emptySet())
    }
  }

  @Test
  fun audit_rogueProfileReturningNonUnsupportedForUnregisteredOpcodes_failsAudit() {
    val baseProfile = StandardTerminalProfile()
    val rogueProfile =
      object : TerminalProfile by baseProfile {
        override fun opcodeSupport(opcode: Int): SupportLevel =
          when (opcode) {
            in baseProfile.classifiedOpcodes -> baseProfile.opcodeSupport(opcode)
            9999 -> SupportLevel.SUPPORTED
            -1 -> SupportLevel.APPROXIMATED
            else -> SupportLevel.UNSUPPORTED
          }
      }

    val result =
      SchemaAuditor.audit(profile = rogueProfile, classifiedOpcodes = baseProfile.classifiedOpcodes)

    assertThat(result.passed).isFalse()
    assertThat(result.mismatchedSupportOpcodes).containsExactly(-1, 9999).inOrder()
    assertThat(result.formatSummary()).contains("mismatchedSupportOpcodes=[-1, 9999]")
  }
}
