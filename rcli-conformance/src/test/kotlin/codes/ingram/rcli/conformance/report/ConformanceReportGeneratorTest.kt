package codes.ingram.rcli.conformance.report

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.schema.OperationSchemaEntry
import codes.ingram.rcli.conformance.schema.OperationsSchema
import codes.ingram.rcli.conformance.schema.OperationsSchemaLoader
import codes.ingram.rcli.conformance.schema.SchemaAuditResult
import codes.ingram.rcli.conformance.schema.SchemaAuditor
import codes.ingram.rcli.conformance.tier1.FrameTraceDiff
import codes.ingram.rcli.conformance.tier1.StateTraceRunner
import codes.ingram.rcli.conformance.tier1.StateTraceSuiteResult
import codes.ingram.rcli.conformance.tier1.TestNoOpPaintContext
import codes.ingram.rcli.conformance.tier2.LayoutBoundsRunner
import codes.ingram.rcli.conformance.tier2.LayoutBoundsSuiteResult
import codes.ingram.rcli.conformance.tier3.ImageParityResult
import codes.ingram.rcli.conformance.tier3.KittyTier3Result
import codes.ingram.rcli.conformance.tier3.StandardTier3Runner
import codes.ingram.rcli.conformance.tier3.StandardTier3SuiteResult
import codes.ingram.rcli.conformance.tier4.Tier4CheckResult
import codes.ingram.rcli.conformance.tier4.Tier4SuiteResult
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.kitty.KittyTerminalProfile
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.Properties
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.Json
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ConformanceReportGeneratorTest {
  private val miniSchema =
    OperationsSchema(
      schemaVersion = "1.0.0",
      targetApiLevel = 8,
      operations =
        listOf(
          OperationSchemaEntry(
            id = 42,
            name = "DrawRect",
            category = "Canvas",
            profiles = listOf("baseline"),
          ),
          OperationSchemaEntry(
            id = 0,
            name = "Header",
            category = "Structure",
            profiles = listOf("baseline"),
          ),
          OperationSchemaEntry(
            id = 239,
            name = "CoreText",
            category = "Layout",
            profiles = listOf("androidx"),
          ),
        ),
    )

  @Test
  fun buildReport_customClassifiers_syncsVersionSortsAndCountsOpcodes() {
    val report =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          linkedMapOf(
            "standard" to
              { id ->
                if (id == 0) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
              },
            "kitty" to
              { id ->
                when (id) {
                  0 -> SupportLevel.SUPPORTED
                  42 -> SupportLevel.APPROXIMATED
                  else -> SupportLevel.UNSUPPORTED
                }
              },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 3, total = 3, status = "ACTIVE")),
        gitSha = "abc1234",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    val expectedVersion = expectedRemoteComposeVersion()
    assertThat(report.remoteComposeArtifactVersion).isEqualTo(expectedVersion)
    assertThat(report.remoteComposeArtifactVersion).matches("\\d+\\.\\d+\\.\\d+.*")
    assertThat(report.totalSchemaOpcodes).isEqualTo(3)

    val standard = report.profiles.first { it.profileId == "standard" }
    assertThat(standard.opcodes.map { it.id }).containsExactly(0, 42, 239).inOrder()
    assertThat(standard.supportedCount).isEqualTo(1)
    assertThat(standard.approximatedCount).isEqualTo(0)
    assertThat(standard.unsupportedCount).isEqualTo(2)

    val kitty = report.profiles.first { it.profileId == "kitty" }
    assertThat(kitty.supportedCount).isEqualTo(1)
    assertThat(kitty.approximatedCount).isEqualTo(1)
    assertThat(kitty.unsupportedCount).isEqualTo(1)
  }

  @Test
  fun buildReport_defaultParameters_wiresLiveStandardAndKittyProfilesAndTiersZeroToFour() {
    val report =
      ConformanceReportGenerator.buildReport(
        gitSha = "live123",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )
    val standardProfile = StandardTerminalProfile()
    val kittyProfile = KittyTerminalProfile()

    assertThat(report.totalSchemaOpcodes).isEqualTo(174)
    assertThat(report.profiles.map { it.profileId }).containsExactly("standard", "kitty").inOrder()

    val standard = report.profiles.first { it.profileId == "standard" }
    assertThat(standard.supportedCount).isEqualTo(113)
    assertThat(standard.approximatedCount).isEqualTo(45)
    assertThat(standard.unsupportedCount).isEqualTo(16)
    assertThat(standard.opcodes).hasSize(174)
    for (entry in standard.opcodes) {
      assertThat(entry.supportLevel).isEqualTo(standardProfile.opcodeSupport(entry.id))
    }

    val kitty = report.profiles.first { it.profileId == "kitty" }
    assertThat(kitty.supportedCount).isEqualTo(163)
    assertThat(kitty.approximatedCount).isEqualTo(3)
    assertThat(kitty.unsupportedCount).isEqualTo(8)
    assertThat(kitty.opcodes).hasSize(174)
    for (entry in kitty.opcodes) {
      assertThat(entry.supportLevel).isEqualTo(kittyProfile.opcodeSupport(entry.id))
    }

    val markdown = ConformanceReportGenerator.renderMarkdown(report)
    assertThat(markdown).contains("| `standard` | 113 | 45 | 16 | 90.8% |")
    assertThat(markdown).contains("| `kitty` | 163 | 3 | 8 | 95.4% |")

    val tiersById = report.tiers.associateBy { it.tierId }
    assertThat(tiersById.keys)
      .containsExactly("Tier 0", "Tier 1", "Tier 2", "Tier 3", "Tier 4")
      .inOrder()
    assertThat(tiersById.getValue("Tier 0"))
      .isEqualTo(TierSummary("Tier 0", "Schema & Opcode Audit", 368, 368, "PASS"))
    assertThat(tiersById.getValue("Tier 1"))
      .isEqualTo(TierSummary("Tier 1", "State-Trace Differential", 81, 81, "PASS"))
    assertThat(tiersById.getValue("Tier 2"))
      .isEqualTo(
        TierSummary("Tier 2", "Layout-Tree Bounds", 81, 81, "PASS (79 exact, 2 approx)"),
      )
    val tier3 = tiersById.getValue("Tier 3")
    assertThat(tier3.name).isEqualTo("Visual & VT100 Parity")
    assertThat(tier3.passed).isEqualTo(92)
    assertThat(tier3.total).isEqualTo(92)
    assertThat(tier3.status).startsWith("PASS (std 81/81, kitty 11/11, min SSIM ")
    assertThat(tiersById.getValue("Tier 4"))
      .isEqualTo(TierSummary("Tier 4", "Interactive Input & Focus", 5, 5, "PASS"))
    assertThat(markdown).doesNotContain("PENDING")
  }

  @Test
  fun writeReportBundle_nonUsLocale_roundTripsJsonAndUsesRootDecimals(
    @TempDir tempDir: Path,
  ) {
    val report =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers =
          linkedMapOf(
            "standard" to
              { id ->
                if (id == 0) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
              },
            "kitty" to
              { id ->
                when (id) {
                  0 -> SupportLevel.SUPPORTED
                  42 -> SupportLevel.APPROXIMATED
                  else -> SupportLevel.UNSUPPORTED
                }
              },
          ),
        tiers = listOf(TierSummary("Tier 0", "Audit", passed = 3, total = 3, status = "PASS")),
        gitSha = "deadbeef",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )

    val previousLocale = Locale.getDefault()
    Locale.setDefault(Locale.FRANCE)
    try {
      ConformanceReportGenerator.writeReportBundle(report, tempDir)
    } finally {
      Locale.setDefault(previousLocale)
    }

    val rawJson = Files.readString(tempDir.resolve("conformance-report.json"))
    val decoded = Json.decodeFromString(ConformanceReport.serializer(), rawJson)
    assertThat(decoded).isEqualTo(report)

    val expectedDimensions =
      mapOf(
        "standard-pie-chart.png" to (800 to 520),
        "standard-modifier-border.png" to (240 to 320),
        "standard-c-text.png" to (320 to 160),
        "kitty-pie-chart.png" to (800 to 520),
        "kitty-modifier-border.png" to (240 to 320),
        "kitty-c-text.png" to (320 to 160),
      )
    for ((fileName, expectedSize) in expectedDimensions) {
      val pngBytes = Files.readAllBytes(tempDir.resolve("screenshots").resolve(fileName))
      assertThat(pngBytes.take(4).map { it.toInt() and 0xFF })
        .containsExactly(0x89, 0x50, 0x4E, 0x47)
        .inOrder()
      Image.makeFromEncoded(pngBytes).use { image ->
        assertThat(image.width to image.height).isEqualTo(expectedSize)
      }
    }

    val md = Files.readString(tempDir.resolve("CONFORMANCE_MATRIX.md"))
    assertThat(md).contains("| `standard` | 1 | 0 | 2 | 33.3% |")
    assertThat(md).contains("| `kitty` | 1 | 1 | 1 | 66.7% |")
    assertThat(md).doesNotContain("33,3%")
    assertThat(md).doesNotContain("66,7%")
    assertThat(ConformanceReportGenerator.formatCoveragePct(0, 0, 0)).isEqualTo("0.0")
  }

  @Test
  fun buildTierSummaries_failingTierZeroOneAndTwo_propagatesFailStatusAndReducedPassedCount() {
    val schema = OperationsSchemaLoader.load()
    val profile = StandardTerminalProfile()
    val reducedMap =
      profile.classifiedOpcodes.filterKeys {
        it != Operations.CORE_TEXT && it != Operations.DRAW_MESH_3D
      }
    val missingOpsAudit = SchemaAuditor.audit(profile = profile, classifiedOpcodes = reducedMap)
    val apiMismatchAudit =
      SchemaAuditor.audit(
        profile = profile,
        schema = schema,
        runtimeApiLevel = schema.targetApiLevel - 1,
        knownRuntimeOpcodes = SchemaAuditor.loadKnownRuntimeOpcodes(),
      )
    val emptyTier0Audit =
      SchemaAuditResult(
        profileId = profile.id,
        schemaVersion = schema.schemaVersion,
        schemaApiLevel = schema.targetApiLevel,
        runtimeApiLevel = schema.targetApiLevel,
        schemaOpcodeCount = 0,
        runtimeOpcodeCount = 0,
        classifiedOpcodeCount = 0,
        missingFromRuntime = emptyList(),
        missingSchemaOpcodes = emptyList(),
        missingRuntimeOpcodes = emptyList(),
        staleClassifiedOpcodes = emptyList(),
        mismatchedSupportOpcodes = emptyList(),
        countsBySupportLevel = emptyMap(),
        schemaCountsBySupportLevel = emptyMap(),
      )

    val textFixture = CuratedCorpusLoader.loadById("c_text")
    val passTier1 = StateTraceRunner.runCuratedFixture(textFixture, profile)
    val failTier1 =
      passTier1.copy(
        diffs = listOf(FrameTraceDiff(0, 0L, "ref", "cand", "synthetic divergence")),
      )
    val mixedTier1 = StateTraceSuiteResult(profile.id, listOf(passTier1, failTier1))
    val emptyTier1 = StateTraceSuiteResult(profile.id, emptyList())

    val passTier2 = LayoutBoundsRunner.runCuratedFixture(textFixture, profile)
    val failTier2 = LayoutBoundsRunner.runCuratedFixture(textFixture, noOpMeasuringProfile())
    assertThat(failTier2.passed).isFalse()
    val mixedTier2 = LayoutBoundsSuiteResult(profile.id, listOf(passTier2, failTier2))
    val emptyTier2 = LayoutBoundsSuiteResult(profile.id, emptyList())

    val failingSummaries =
      ConformanceReportGenerator.buildTierSummaries(missingOpsAudit, mixedTier1, mixedTier2)
    assertThat(failingSummaries[0])
      .isEqualTo(TierSummary("Tier 0", "Schema & Opcode Audit", 182, 184, "FAIL"))
    assertThat(failingSummaries[1])
      .isEqualTo(TierSummary("Tier 1", "State-Trace Differential", 1, 2, "FAIL"))
    assertThat(failingSummaries[2])
      .isEqualTo(TierSummary("Tier 2", "Layout-Tree Bounds", 1, 2, "FAIL (1 failed)"))

    val apiMismatchSummary =
      ConformanceReportGenerator.buildTierSummaries(apiMismatchAudit, emptyTier1, emptyTier2)
    assertThat(apiMismatchSummary[0])
      .isEqualTo(TierSummary("Tier 0", "Schema & Opcode Audit", 183, 184, "FAIL"))
    assertThat(apiMismatchSummary[1])
      .isEqualTo(TierSummary("Tier 1", "State-Trace Differential", 0, 0, "FAIL"))
    assertThat(apiMismatchSummary[2].passed).isEqualTo(0)
    assertThat(apiMismatchSummary[2].total).isEqualTo(0)
    assertThat(apiMismatchSummary[2].status).startsWith("FAIL")

    val emptyTier0Summary =
      ConformanceReportGenerator.buildTierSummaries(emptyTier0Audit, emptyTier1, emptyTier2)
    assertThat(emptyTier0Summary[0])
      .isEqualTo(TierSummary("Tier 0", "Schema & Opcode Audit", 0, 0, "FAIL"))
  }

  @Test
  fun buildTierSummaries_multiProfileTierZeroFailureAndEmpty_propagatesFailStatus() {
    val schema = OperationsSchemaLoader.load()
    val standardProfile = StandardTerminalProfile()
    val kittyProfile = KittyTerminalProfile()
    val passingStandardAudit = SchemaAuditor.audit(profile = standardProfile, schema = schema)
    val reducedKittyMap =
      kittyProfile.classifiedOpcodes.filterKeys {
        it != Operations.CORE_TEXT && it != Operations.DRAW_MESH_3D
      }
    val failingKittyAudit =
      SchemaAuditor.audit(profile = kittyProfile, classifiedOpcodes = reducedKittyMap)
    val emptyTier1 = StateTraceSuiteResult(standardProfile.id, emptyList())
    val emptyTier2 = LayoutBoundsSuiteResult(standardProfile.id, emptyList())

    val multiProfileFail =
      ConformanceReportGenerator.buildTierSummaries(
        tier0Audits = listOf(passingStandardAudit, failingKittyAudit),
        tier1Suite = emptyTier1,
        tier2Suite = emptyTier2,
      )
    assertThat(multiProfileFail[0])
      .isEqualTo(TierSummary("Tier 0", "Schema & Opcode Audit", 366, 368, "FAIL"))

    val noAuditsSummary =
      ConformanceReportGenerator.buildTierSummaries(
        tier0Audits = emptyList(),
        tier1Suite = emptyTier1,
        tier2Suite = emptyTier2,
      )
    assertThat(noAuditsSummary[0])
      .isEqualTo(TierSummary("Tier 0", "Schema & Opcode Audit", 0, 0, "FAIL"))
  }

  @Test
  fun buildTierSummaries_failingTierThreeAndFour_propagatesFailStatusAndReducedPassedCount() {
    val schema = OperationsSchemaLoader.load()
    val profile = StandardTerminalProfile()
    val tier0 = SchemaAuditor.audit(profile = profile, schema = schema)
    val textFixture = CuratedCorpusLoader.loadById("c_text")
    val tier1 =
      StateTraceSuiteResult(profile.id, listOf(StateTraceRunner.runCuratedFixture(textFixture)))
    val tier2 =
      LayoutBoundsSuiteResult(profile.id, listOf(LayoutBoundsRunner.runCuratedFixture(textFixture)))
    val passStd3 = StandardTier3Runner.runCuratedFixture(textFixture, profile)
    val failStd3 = passStd3.copy(malformedSequences = listOf("bad CSI"))
    val failKitty3 =
      KittyTier3Result(
        fixtureId = "bad_kitty",
        wireByteCount = 12,
        malformedSequences = emptyList(),
        activePlacementCount = 0,
        parity = ImageParityResult(0.42, 0.5, 0.5, 8, 8),
        referencePng = ByteArray(0),
        compositedPng = ByteArray(0),
      )
    val mixedTier4 =
      Tier4SuiteResult(
        listOf(
          Tier4CheckResult("focus", passed = true),
          Tier4CheckResult("mouse", passed = false, detail = "missed click"),
        ),
      )

    val mixed =
      ConformanceReportGenerator.buildTierSummaries(
        tier0Audit = tier0,
        tier1Suite = tier1,
        tier2Suite = tier2,
        tier3StandardSuite = StandardTier3SuiteResult(profile.id, listOf(passStd3, failStd3)),
        tier3KittyResults = listOf(failKitty3),
        tier4Suite = mixedTier4,
      )
    assertThat(mixed[3])
      .isEqualTo(TierSummary("Tier 3", "Visual & VT100 Parity", 1, 3, "FAIL (2 failed)"))
    assertThat(mixed[4])
      .isEqualTo(TierSummary("Tier 4", "Interactive Input & Focus", 1, 2, "FAIL (1 failed)"))

    val empty = ConformanceReportGenerator.buildTierSummaries(tier0, tier1, tier2)
    assertThat(empty[3])
      .isEqualTo(TierSummary("Tier 3", "Visual & VT100 Parity", 0, 0, "FAIL (0 fixtures)"))
    assertThat(empty[4])
      .isEqualTo(TierSummary("Tier 4", "Interactive Input & Focus", 0, 0, "FAIL (0 checks)"))
  }

  @Test
  fun buildReport_repeatedInvocationsWithFixedTimestamp_producesByteIdenticalJsonAndPreviews(
    @TempDir tempDir: Path,
  ) {
    val dirA = tempDir.resolve("runA")
    val dirB = tempDir.resolve("runB")
    val reportA =
      ConformanceReportGenerator.buildReport(
        gitSha = "det123",
        generatedAtIso = "2026-12-24T00:00:00Z",
      )
    val reportB =
      ConformanceReportGenerator.buildReport(
        gitSha = "det123",
        generatedAtIso = "2026-12-24T00:00:00Z",
      )
    ConformanceReportGenerator.writeReportBundle(reportA, dirA)
    ConformanceReportGenerator.writeReportBundle(reportB, dirB)

    assertThat(Files.readAllBytes(dirA.resolve("conformance-report.json")))
      .isEqualTo(Files.readAllBytes(dirB.resolve("conformance-report.json")))
    assertThat(Files.readAllBytes(dirA.resolve("CONFORMANCE_MATRIX.md")))
      .isEqualTo(Files.readAllBytes(dirB.resolve("CONFORMANCE_MATRIX.md")))
    for (spec in StandardPreviewGallery.DEFAULT_PREVIEWS + KittyPreviewGallery.DEFAULT_PREVIEWS) {
      assertThat(Files.readAllBytes(dirA.resolve("screenshots").resolve(spec.fileName)))
        .isEqualTo(Files.readAllBytes(dirB.resolve("screenshots").resolve(spec.fileName)))
    }
  }

  @Test
  fun renderAll_defaultGalleryAndInvalidSpecs_emitsValidAnsiNonBlankPngsAndRejectsUnsafeInputs() {
    val rendered = StandardPreviewGallery.renderAll()
    assertThat(rendered.map { it.spec.id })
      .containsExactly("pie_chart", "c_modifier_border", "c_text")
      .inOrder()

    // Defensive copy & unmodifiability invariants.
    val firstCopy = rendered.first().pngBytes()
    val originalFirstByte = firstCopy[0]
    firstCopy[0] = (originalFirstByte.toInt() xor 0xFF).toByte()
    assertThat(rendered.first().pngBytes()[0]).isEqualTo(originalFirstByte)
    assertFailsWith<UnsupportedOperationException> { (rendered as MutableList<*>).clear() }
    assertFailsWith<UnsupportedOperationException> {
      (StandardPreviewGallery.DEFAULT_PREVIEWS as MutableList<*>).clear()
    }

    val byId = rendered.associateBy { it.spec.id }
    for (preview in rendered) {
      assertThat(preview.ansiOutput).contains("\u001B[")
      assertThat(preview.pngByteCount).isGreaterThan(100)
      assertThat(distinctPixelColors(preview.pngBytes())).isGreaterThan(2)
    }

    val pieText = gridText(byId.getValue("pie_chart"))
    assertThat(pieText.any { it.code in 0x2801..0x28FF }).isTrue()
    assertThat(pieText).contains("Android")
    assertThat(gridText(byId.getValue("c_modifier_border"))).contains("╭")
    val cTextGrid = gridText(byId.getValue("c_text"))
    assertThat(cTextGrid).contains("Basic Text")
    assertThat(cTextGrid).contains("Italic Blue")

    // Negative controls: unsafe filenames, blank fields, and duplicate filenames.
    val validMetrics = TerminalMetrics(columns = 20, rows = 10)
    for (badFileName in
      listOf("../escape.png", "a..b.png", "sub/file.png", "sub\\file.png", "a.jpg")) {
      assertFailsWith<IllegalArgumentException> {
        StandardPreviewSpec("id", "c_text", "Title", badFileName, validMetrics)
      }
    }
    assertFailsWith<IllegalArgumentException> {
      StandardPreviewSpec(" ", "c_text", "Title", "ok.png", validMetrics)
    }
    assertFailsWith<IllegalArgumentException> {
      StandardPreviewSpec("id", "", "Title", "ok.png", validMetrics)
    }
    assertFailsWith<IllegalArgumentException> {
      StandardPreviewSpec("id", "c_text", "  ", "ok.png", validMetrics)
    }
    val dupA = StandardPreviewSpec("a", "c_text", "A", "dup.png", validMetrics)
    val dupB = StandardPreviewSpec("b", "c_text", "B", "dup.png", validMetrics)
    assertFailsWith<IllegalArgumentException> {
      StandardPreviewGallery.renderAll(listOf(dupA, dupB))
    }
  }

  @Test
  fun renderAll_kittyGalleryAndCrossGalleryDuplicates_emitsGraphicsLayersAndRejectsCollisions(
    @TempDir tempDir: Path,
  ) {
    val rendered = KittyPreviewGallery.renderAll()
    assertThat(rendered.map { it.spec.id })
      .containsExactly("kitty_pie_chart", "kitty_c_modifier_border", "kitty_c_text")
      .inOrder()

    assertFailsWith<UnsupportedOperationException> { (rendered as MutableList<*>).clear() }
    assertFailsWith<UnsupportedOperationException> {
      (KittyPreviewGallery.DEFAULT_PREVIEWS as MutableList<*>).clear()
    }

    val byId = rendered.associateBy { it.spec.id }
    for (preview in rendered) {
      assertThat(preview.ansiOutput).contains("\u001B[?2026h")
      assertThat(preview.ansiOutput).contains("\u001B[?2026l")
      assertThat(preview.pngByteCount).isGreaterThan(100)
      assertThat(distinctPixelColors(preview.pngBytes())).isGreaterThan(2)
    }

    val piePreview = byId.getValue("kitty_pie_chart")
    assertThat(piePreview.frame.graphicsLayers).isNotEmpty()
    assertThat(piePreview.ansiOutput).contains("\u001B_G")

    // Negative controls: duplicate filenames within Kitty gallery and across Standard + Kitty.
    val validMetrics = TerminalMetrics(columns = 20, rows = 10)
    val dupA = StandardPreviewSpec("a", "c_text", "A", "dup.png", validMetrics)
    val dupB = StandardPreviewSpec("b", "c_text", "B", "dup.png", validMetrics)
    assertFailsWith<IllegalArgumentException> {
      KittyPreviewGallery.renderAll(listOf(dupA, dupB))
    }

    val miniReport =
      ConformanceReportGenerator.buildReport(
        schema = miniSchema,
        profileClassifiers = linkedMapOf("standard" to { SupportLevel.SUPPORTED }),
        tiers = emptyList(),
        gitSha = "dupcheck",
        generatedAtIso = "2026-12-22T00:00:00Z",
      )
    val collisionDir = tempDir.resolve("collision")
    assertFailsWith<IllegalArgumentException> {
      ConformanceReportGenerator.writeReportBundle(
        report = miniReport,
        outputDir = collisionDir,
        previews = listOf(dupA),
        kittyPreviews = listOf(dupB),
      )
    }
    assertThat(Files.exists(collisionDir)).isFalse()
  }

  private fun noOpMeasuringProfile(): TerminalProfile =
    object : TerminalProfile {
      private val delegate = StandardTerminalProfile()
      override val id: String = "noop-test"
      override val capabilities = delegate.capabilities

      override fun opcodeSupport(opcode: Int): SupportLevel = delegate.opcodeSupport(opcode)

      override fun createPaintContext(
        context: RemoteContext,
        metrics: TerminalMetrics,
        surface: TerminalSurfaceWriter,
      ): PaintContext = TestNoOpPaintContext(context)
    }

  private fun gridText(preview: RenderedPreview): String = buildString {
    val grid = preview.frame.grid
    for (row in 0 until grid.rows) {
      for (col in 0 until grid.columns) {
        append(grid[col, row].grapheme)
      }
      append('\n')
    }
  }

  private fun distinctPixelColors(pngBytes: ByteArray): Int =
    Image.makeFromEncoded(pngBytes).use { image ->
      Bitmap().use { bitmap ->
        bitmap.allocPixels(image.imageInfo)
        assertThat(image.readPixels(bitmap, 0, 0)).isTrue()
        sampleDistinctColorCount(bitmap)
      }
    }

  private fun sampleDistinctColorCount(bitmap: Bitmap): Int {
    val colors = HashSet<Int>()
    for (y in 0 until bitmap.height step 2) {
      for (x in 0 until bitmap.width step 2) {
        colors.add(bitmap.getColor(x, y))
      }
    }
    return colors.size
  }

  private fun expectedRemoteComposeVersion(): String {
    System.getProperty("rcli.expectedRemoteComposeVersion")
      ?.takeIf { it.isNotBlank() }
      ?.let {
        return it
      }
    val props = Properties()
    val stream =
      checkNotNull(javaClass.classLoader.getResourceAsStream("rcli-conformance.properties"))
    stream.use { props.load(it) }
    return checkNotNull(props.getProperty("remoteComposeVersion")).trim()
  }
}
