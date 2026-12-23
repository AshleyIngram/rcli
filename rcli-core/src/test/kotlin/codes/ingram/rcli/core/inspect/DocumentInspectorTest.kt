package codes.ingram.rcli.core.inspect

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.ClickArea
import androidx.compose.remote.core.operations.ColorExpression
import androidx.compose.remote.core.operations.ConditionalOperations
import androidx.compose.remote.core.operations.DrawCircle
import androidx.compose.remote.core.operations.DrawRect
import androidx.compose.remote.core.operations.FloatConstant
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.RootContentDescription
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.ImpulseOperation
import androidx.compose.remote.core.operations.layout.ImpulseProcess
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.LoopOperation
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.CollapsibleColumnLayout
import androidx.compose.remote.core.operations.layout.managers.CollapsibleRowLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.managers.RowLayout
import androidx.compose.remote.core.operations.layout.managers.TextInputLayout
import androidx.compose.remote.core.operations.layout.modifiers.DrawContentOperation
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.PaddingModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.utilities.IntMap
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.util.Locale
import org.junit.jupiter.api.Test

class DocumentInspectorTest {
  @Test
  fun inspect_emptyUninitializedDocument_returnsZeroCountsAndEmptyCollections() {
    val document = CoreDocument()
    val profile = stubProfile(id = "standard") { SupportLevel.SUPPORTED }

    val inspection = DocumentInspector.inspect(document, profile)

    assertThat(inspection.apiLevel).isEqualTo(0)
    assertThat(inspection.declaredProfiles).isEqualTo(0)
    assertThat(inspection.width).isEqualTo(0)
    assertThat(inspection.height).isEqualTo(0)
    assertThat(inspection.contentDescription).isNull()
    assertThat(inspection.totalOperations).isEqualTo(0)
    assertThat(inspection.namedVariables).isEmpty()
    assertThat(inspection.compatibilityReport.diagnostics).isEmpty()
    assertThat(inspection.compatibilityReport.totalOperations).isEqualTo(0)
    assertThat(inspection.compatibilityReport.isFullySupported).isTrue()
    assertThat(DocumentInspector.dumpLayoutTree(document)).isEmpty()
  }

  @Test
  fun inspect_pureCanvasDocumentWithoutLayout_countsOpcodesAndDumpsEmptyTree() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 320, height = 200, profiles = RcProfiles.PROFILE_ANDROIDX)
      PaintData.apply(wb, PaintBundle())
      DrawRect.apply(wb, 0f, 0f, 100f, 50f)
      DrawRect.apply(wb, 10f, 10f, 40f, 20f)
      DrawCircle.apply(wb, 50f, 50f, 12f)
      ClickArea.apply(wb, 1, 0, 0f, 0f, 100f, 50f, 0)
    }
    val profile = stubProfile(id = "standard") { SupportLevel.SUPPORTED }

    val inspection = DocumentInspector.inspect(document, profile)
    val byOpcode = inspection.compatibilityReport.diagnostics.associateBy { it.opcode }

    assertThat(DocumentInspector.dumpLayoutTree(document)).isEmpty()
    assertThat(inspection.apiLevel).isEqualTo(8)
    assertThat(inspection.declaredProfiles).isEqualTo(RcProfiles.PROFILE_ANDROIDX)
    assertThat(inspection.width).isEqualTo(320)
    assertThat(inspection.height).isEqualTo(200)
    assertThat(byOpcode.keys.toList())
      .containsExactly(
        Operations.HEADER,
        Operations.PAINT_VALUES,
        Operations.DRAW_RECT,
        Operations.DRAW_CIRCLE,
        Operations.CLICK_AREA,
      )
      .inOrder()
    assertThat(byOpcode.getValue(Operations.DRAW_RECT).count).isEqualTo(2)
    assertThat(byOpcode.getValue(Operations.DRAW_CIRCLE).count).isEqualTo(1)
    assertThat(inspection.totalOperations).isEqualTo(6)
    assertThat(inspection.totalOperations)
      .isEqualTo(inspection.compatibilityReport.diagnostics.sumOf { it.count })
  }

  @Test
  fun inspect_nestedLayoutModifiersConditionalsAndLoop_countsEveryNestedOpcodeOnce() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 400, height = 300, profiles = RcProfiles.PROFILE_ANDROIDX)
      TextData.apply(wb, 42, "Hello")
      RootLayoutComponent.apply(wb, 1)
      ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      PaddingModifierOperation.apply(wb, 4f, 4f, 4f, 4f)
      ClickModifierOperation.apply(wb)
      ContainerEnd.apply(wb)
      LayoutComponentContent.apply(wb, 3)
      RowLayout.apply(wb, 4, -1, 0, 0, 0f)
      LayoutComponentContent.apply(wb, 5)
      BoxLayout.apply(wb, 6, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 40f)
      ContainerEnd.apply(wb)
      writeCoreText(wb, componentId = 7, textId = 42)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ConditionalOperations.apply(wb, ConditionalOperations.TYPE_EQ, 1f, 1f)
      DrawRect.apply(wb, 0f, 0f, 10f, 10f)
      LoopOperation.apply(wb, 50, 0f, 1f, 3f)
      DrawCircle.apply(wb, 5f, 5f, 2f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    val profile = stubProfile(id = "standard") { SupportLevel.SUPPORTED }

    val inspection = DocumentInspector.inspect(document, profile)
    val diagnostics = inspection.compatibilityReport.diagnostics
    val counts = diagnostics.associate { it.opcode to it.count }

    assertThat(diagnostics.map { it.opcode }).isInStrictOrder()
    assertThat(counts)
      .containsExactlyEntriesIn(
        mapOf(
          Operations.HEADER to 1,
          Operations.MODIFIER_WIDTH to 1,
          Operations.DRAW_RECT to 1,
          Operations.DRAW_CIRCLE to 1,
          Operations.MODIFIER_PADDING to 1,
          Operations.MODIFIER_CLICK to 1,
          Operations.MODIFIER_HEIGHT to 1,
          Operations.DATA_TEXT to 1,
          Operations.CONDITIONAL_OPERATIONS to 1,
          Operations.LAYOUT_ROOT to 1,
          Operations.LAYOUT_CONTENT to 2,
          Operations.LAYOUT_BOX to 1,
          Operations.LAYOUT_ROW to 1,
          Operations.LAYOUT_COLUMN to 1,
          Operations.LOOP_START to 1,
          Operations.CORE_TEXT to 1,
        ),
      )
    assertThat(inspection.totalOperations).isEqualTo(17)
    assertThat(inspection.totalOperations).isEqualTo(diagnostics.sumOf { it.count })
    assertThat(inspection.compatibilityReport.totalOperations).isEqualTo(17)
  }

  @Test
  fun inspect_drawContentModifierAndCyclicReferences_countsDrawContentAndTerminatesSafely() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 120, height = 80, profiles = 0)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      DrawContentOperation.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    // Introduce an explicit cycle in the root container list to verify identity-visited cycle
    // guard.
    val root = requireNotNull(document.rootLayoutComponent)
    root.list.add(root)

    val report =
      DocumentInspector.buildCompatibilityReport(
        document = document,
        profile = stubProfile(id = "standard") { SupportLevel.SUPPORTED },
      )
    val counts = report.diagnostics.associate { it.opcode to it.count }

    assertThat(counts[Operations.MODIFIER_DRAW_CONTENT]).isEqualTo(1)
    assertThat(counts[Operations.LAYOUT_ROOT]).isEqualTo(1)
    assertThat(counts[Operations.LAYOUT_BOX]).isEqualTo(1)
    assertThat(report.totalOperations).isEqualTo(4)
  }

  @Test
  fun inspect_headerVersionsV6V7V8AndContentDescriptions_extractsAccurateMetadata() {
    val v6Doc = inflateDocument { wb ->
      Header.apply(
        wb,
        6,
        shortArrayOf(Header.DOC_WIDTH, Header.DOC_HEIGHT),
        arrayOf<Any>(640, 480),
      )
      TextData.apply(wb, 42, "Legacy Canvas")
      RootContentDescription.apply(wb, 42)
    }
    val v7Doc = inflateDocument { wb ->
      Header.apply(
        wb,
        7,
        shortArrayOf(Header.DOC_WIDTH, Header.DOC_HEIGHT, Header.DOC_CONTENT_DESCRIPTION),
        arrayOf<Any>(200, 150, "Header Description"),
      )
    }
    val v8Doc = inflateDocument { wb ->
      writeV8Header(wb, width = 800, height = 600, profiles = RcProfiles.PROFILE_WIDGETS)
    }
    val profile = stubProfile(id = "standard") { SupportLevel.SUPPORTED }

    val v6Inspection = DocumentInspector.inspect(v6Doc, profile)
    val v7Inspection = DocumentInspector.inspect(v7Doc, profile)
    val v8Inspection = DocumentInspector.inspect(v8Doc, profile)

    assertThat(v6Inspection.apiLevel).isEqualTo(6)
    assertThat(v6Inspection.width).isEqualTo(640)
    assertThat(v6Inspection.height).isEqualTo(480)
    assertThat(v6Inspection.contentDescription).isEqualTo("Legacy Canvas")

    assertThat(v7Inspection.apiLevel).isEqualTo(7)
    assertThat(v7Inspection.width).isEqualTo(200)
    assertThat(v7Inspection.height).isEqualTo(150)
    assertThat(v7Inspection.contentDescription).isEqualTo("Header Description")

    assertThat(v8Inspection.apiLevel).isEqualTo(8)
    assertThat(v8Inspection.declaredProfiles).isEqualTo(RcProfiles.PROFILE_WIDGETS)
    assertThat(v8Inspection.width).isEqualTo(800)
    assertThat(v8Inspection.height).isEqualTo(600)
    assertThat(v8Inspection.contentDescription).isNull()
  }

  @Test
  fun inspect_multipleNamedVariablesIncludingNested_extractsAndSortsDeterministically() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 200, height = 100, profiles = 0)
      NamedVariable.apply(wb, 50, NamedVariable.STRING_TYPE, "title")
      NamedVariable.apply(wb, 42, NamedVariable.COLOR_TYPE, "accent")
      NamedVariable.apply(wb, 42, NamedVariable.FLOAT_TYPE, "progress")
      ConditionalOperations.apply(wb, ConditionalOperations.TYPE_EQ, 1f, 1f)
      NamedVariable.apply(wb, 45, NamedVariable.INT_TYPE, "count")
      // Duplicate declaration should be deduplicated cleanly.
      NamedVariable.apply(wb, 50, NamedVariable.STRING_TYPE, "title")
      ContainerEnd.apply(wb)
    }
    val profile = stubProfile(id = "standard") { SupportLevel.SUPPORTED }

    val inspection = DocumentInspector.inspect(document, profile)

    assertThat(inspection.namedVariables)
      .containsExactly(
        NamedVariableInfo(id = 42, name = "progress", type = NamedVariable.FLOAT_TYPE),
        NamedVariableInfo(id = 42, name = "accent", type = NamedVariable.COLOR_TYPE),
        NamedVariableInfo(id = 45, name = "count", type = NamedVariable.INT_TYPE),
        NamedVariableInfo(id = 50, name = "title", type = NamedVariable.STRING_TYPE),
      )
      .inOrder()
  }

  @Test
  fun buildCompatibilityReport_mixedSupportLevels_computesTalliesAndFullSupportControls() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 100, height = 100, profiles = RcProfiles.PROFILE_ANDROIDX)
      FloatConstant.apply(wb, 42, 1.5f)
      DrawRect.apply(wb, 0f, 0f, 10f, 10f)
      DrawCircle.apply(wb, 5f, 5f, 3f)
    }
    val mixedProfile =
      stubProfile(id = "standard") { opcode ->
        when (opcode) {
          Operations.HEADER,
          Operations.DATA_FLOAT -> SupportLevel.SUPPORTED
          Operations.DRAW_RECT -> SupportLevel.APPROXIMATED
          else -> SupportLevel.UNSUPPORTED
        }
      }
    val fullProfile = stubProfile(id = "kitty") { SupportLevel.SUPPORTED }

    val mixedReport = DocumentInspector.buildCompatibilityReport(document, mixedProfile)
    val fullReport = DocumentInspector.buildCompatibilityReport(document, fullProfile)

    assertThat(mixedReport.profileId).isEqualTo("standard")
    assertThat(mixedReport.supportedOpcodeCount).isEqualTo(2)
    assertThat(mixedReport.approximatedOpcodeCount).isEqualTo(1)
    assertThat(mixedReport.unsupportedOpcodeCount).isEqualTo(1)
    assertThat(mixedReport.isFullySupported).isFalse()

    // Negative control: when every opcode is SUPPORTED, isFullySupported becomes true.
    assertThat(fullReport.supportedOpcodeCount).isEqualTo(4)
    assertThat(fullReport.approximatedOpcodeCount).isEqualTo(0)
    assertThat(fullReport.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(fullReport.isFullySupported).isTrue()
  }

  @Test
  fun buildCompatibilityReport_customAndBlankOpcodeNameResolver_usesCustomNameWithFallback() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 100, height = 100, profiles = 0)
      DrawRect.apply(wb, 0f, 0f, 10f, 10f)
    }
    val profile = stubProfile(id = "standard") { SupportLevel.SUPPORTED }

    val report =
      DocumentInspector.buildCompatibilityReport(document, profile) { opcode ->
        if (opcode == Operations.DRAW_RECT) "CustomRect" else "   "
      }
    val namesByOpcode = report.diagnostics.associate { it.opcode to it.name }

    assertThat(namesByOpcode[Operations.HEADER]).isEqualTo("OP_${Operations.HEADER}")
    assertThat(namesByOpcode[Operations.DRAW_RECT]).isEqualTo("CustomRect")
  }

  @Test
  fun defaultOpcodeName_knownAndUnknownOpcodes_returnsCanonicalNameOrFallback() {
    assertThat(DocumentInspector.defaultOpcodeName(Operations.HEADER)).isEqualTo("HEADER")
    assertThat(DocumentInspector.defaultOpcodeName(Operations.CONDITIONAL_OPERATIONS))
      .isEqualTo("CONDITIONAL_OPERATIONS")
    assertThat(DocumentInspector.defaultOpcodeName(Operations.LAYOUT_ROOT)).isEqualTo("LAYOUT_ROOT")
    assertThat(DocumentInspector.defaultOpcodeName(Operations.CORE_TEXT)).isEqualTo("CORE_TEXT")
    assertThat(DocumentInspector.defaultOpcodeName(999)).isEqualTo("OP_999")
    assertThat(DocumentInspector.defaultOpcodeName(-1)).isEqualTo("OP_-1")
  }

  @Test
  fun dumpLayoutTree_measuredMultiDepthHierarchy_formatsIndentedCanonicalBounds() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 200, height = 160, profiles = RcProfiles.PROFILE_ANDROIDX)
      RootLayoutComponent.apply(wb, 1)
      ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      PaddingModifierOperation.apply(wb, 10f, 20f, 10f, 20f)
      LayoutComponentContent.apply(wb, 3)
      BoxLayout.apply(wb, 4, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 100f)
      HeightModifierOperation.apply(wb, 0, 50f)
      ContainerEnd.apply(wb)
      BoxLayout.apply(wb, 5, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 30f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    measureDocument(document, width = 200f, height = 160f)

    val dump = DocumentInspector.dumpLayoutTree(document)

    assertThat(dump).doesNotContain("\n\n")
    assertThat(dump.endsWith("\n")).isFalse()
    assertThat(dump)
      .isEqualTo(
        """
        LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=120.0 h=120.0 vis=VISIBLE
          LAYOUT id=2 type=ColumnLayout x=0.0 y=0.0 w=120.0 h=120.0 vis=VISIBLE
            LAYOUT id=4 type=BoxLayout x=0.0 y=0.0 w=100.0 h=50.0 vis=VISIBLE
            LAYOUT id=5 type=BoxLayout x=0.0 y=50.0 w=80.0 h=30.0 vis=VISIBLE
        """
          .trimIndent(),
      )
  }

  @Test
  fun dumpLayoutTree_visibilityModesAndOverrides_resolvesCanonicalVisibilityLabels() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 200, height = 100, profiles = 0)
      RootLayoutComponent.apply(wb, 1)
      ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      LayoutComponentContent.apply(wb, 3)
      BoxLayout.apply(wb, 10, -1, 0, 0)
      ContainerEnd.apply(wb)
      BoxLayout.apply(wb, 11, -1, 0, 0)
      ContainerEnd.apply(wb)
      BoxLayout.apply(wb, 12, -1, 0, 0)
      ContainerEnd.apply(wb)
      BoxLayout.apply(wb, 13, -1, 0, 0)
      ContainerEnd.apply(wb)
      BoxLayout.apply(wb, 14, -1, 0, 0)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    val column = document.getComponent(2) as ColumnLayout
    val childrenById = column.childrenComponents.associateBy { it.componentId }
    childrenById.getValue(10).mVisibility = Component.Visibility.GONE
    childrenById.getValue(11).mVisibility = Component.Visibility.INVISIBLE
    childrenById.getValue(12).mVisibility =
      Component.Visibility.VISIBLE or Component.Visibility.OVERRIDE_GONE
    childrenById.getValue(13).mVisibility =
      Component.Visibility.VISIBLE or Component.Visibility.OVERRIDE_INVISIBLE
    childrenById.getValue(14).mVisibility =
      Component.Visibility.GONE or Component.Visibility.OVERRIDE_VISIBLE

    val lines = DocumentInspector.dumpLayoutTree(document).lines()

    assertThat(lines)
      .containsExactly(
        "LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=0.0 h=0.0 vis=VISIBLE",
        "  LAYOUT id=2 type=ColumnLayout x=0.0 y=0.0 w=0.0 h=0.0 vis=VISIBLE",
        "    LAYOUT id=10 type=BoxLayout x=0.0 y=0.0 w=0.0 h=0.0 vis=GONE",
        "    LAYOUT id=11 type=BoxLayout x=0.0 y=0.0 w=0.0 h=0.0 vis=INVISIBLE",
        "    LAYOUT id=12 type=BoxLayout x=0.0 y=0.0 w=0.0 h=0.0 vis=GONE",
        "    LAYOUT id=13 type=BoxLayout x=0.0 y=0.0 w=0.0 h=0.0 vis=INVISIBLE",
        "    LAYOUT id=14 type=BoxLayout x=0.0 y=0.0 w=0.0 h=0.0 vis=VISIBLE",
      )
      .inOrder()
  }

  @Test
  fun dumpLayoutTree_negativeZeroNonFiniteAndFrenchLocale_formatsDeterministicallyWithRootLocale() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 100, height = 100, profiles = 0)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    val box = document.getComponent(2) as BoxLayout
    box.setX(-0.0f)
    box.setY(-0.001f)
    box.setWidth(12.34f)
    box.setHeight(Float.NaN)
    val root = requireNotNull(document.rootLayoutComponent)
    root.setWidth(Float.POSITIVE_INFINITY)
    root.setHeight(Float.NEGATIVE_INFINITY)

    val previousLocale = Locale.getDefault()
    Locale.setDefault(Locale.FRANCE)
    val dump =
      try {
        DocumentInspector.dumpLayoutTree(document)
      } finally {
        Locale.setDefault(previousLocale)
      }

    assertThat(dump)
      .isEqualTo(
        """
        LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=Infinity h=-Infinity vis=VISIBLE
          LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=12.3 h=NaN vis=VISIBLE
        """
          .trimIndent(),
      )
  }

  @Test
  fun dumpLayoutTree_cyclicComponentGraph_terminatesWithoutStackOverflow() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 100, height = 100, profiles = 0)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    val root = requireNotNull(document.rootLayoutComponent)
    val box = document.getComponent(2) as BoxLayout
    box.childrenComponents.add(root)
    box.childrenComponents.add(box)

    val dump = DocumentInspector.dumpLayoutTree(document)

    assertThat(dump.lines())
      .containsExactly(
        "LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=0.0 h=0.0 vis=VISIBLE",
        "  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=0.0 h=0.0 vis=VISIBLE",
      )
      .inOrder()
  }

  @Test
  fun inspect_collapsibleAndTextInputLayouts_reportsExactSubclassOpcodes() {
    val document = inflateDocument { wb ->
      writeV8Header(
        wb,
        width = 200,
        height = 120,
        profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
      )
      TextData.apply(wb, 42, "Input")
      RootLayoutComponent.apply(wb, 1)
      CollapsibleColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      LayoutComponentContent.apply(wb, 3)
      CollapsibleRowLayout.apply(wb, 4, -1, 0, 0, 0f)
      LayoutComponentContent.apply(wb, 5)
      TextInputLayout.apply(wb, 6, -1, 42, 0, 0, 0, 0, 0, 0, 0)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    val strictProfile =
      stubProfile(id = "strict") { opcode ->
        when (opcode) {
          Operations.LAYOUT_COLLAPSIBLE_COLUMN,
          Operations.LAYOUT_COLLAPSIBLE_ROW,
          Operations.LAYOUT_TEXT_INPUT -> SupportLevel.UNSUPPORTED
          else -> SupportLevel.SUPPORTED
        }
      }

    val inspection = DocumentInspector.inspect(document, strictProfile)
    val counts = inspection.compatibilityReport.diagnostics.associate { it.opcode to it.count }

    assertThat(counts[Operations.LAYOUT_COLLAPSIBLE_COLUMN]).isEqualTo(1)
    assertThat(counts[Operations.LAYOUT_COLLAPSIBLE_ROW]).isEqualTo(1)
    assertThat(counts[Operations.LAYOUT_TEXT_INPUT]).isEqualTo(1)
    assertThat(counts).doesNotContainKey(Operations.LAYOUT_COLUMN)
    assertThat(counts).doesNotContainKey(Operations.LAYOUT_ROW)
    assertThat(counts).doesNotContainKey(Operations.LAYOUT_BOX)
    assertThat(inspection.compatibilityReport.isFullySupported).isFalse()
    assertThat(inspection.compatibilityReport.unsupportedOpcodeCount).isEqualTo(3)
  }

  @Test
  fun inspect_colorExpressionHsvAndIdArgb_countsOpcodeWithoutMutatingOrCrashing() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 100, height = 100, profiles = 0)
      FloatConstant.apply(wb, 50, 0.75f)
      FloatConstant.apply(wb, 51, 0.5f)
      ColorExpression.apply(
        wb,
        42,
        (0xFF shl 16) or ColorExpression.HSV_MODE.toInt(),
        java.lang.Float.floatToRawIntBits(0.5f),
        java.lang.Float.floatToRawIntBits(1.0f),
        Utils.asNan(50),
      )
      ColorExpression.apply(wb, 43, Utils.asNan(51), 0.2f, 0.4f, 0.8f)
    }
    val context = TerminalRemoteContext().apply { setPaintContext(NoOpPaintContext(this)) }
    document.initializeContext(context)
    val hsvOp = document.operations.filterIsInstance<ColorExpression>().first { it.mId == 42 }
    hsvOp.updateVariables(context)
    hsvOp.apply(context)
    val colorBefore = context.getColor(42)
    val outValueBefore = hsvOp.mOutValue
    val color1Before = hsvOp.mColor1
    val color2Before = hsvOp.mColor2

    val inspection =
      DocumentInspector.inspect(document, stubProfile(id = "standard") { SupportLevel.SUPPORTED })
    val counts = inspection.compatibilityReport.diagnostics.associate { it.opcode to it.count }
    hsvOp.apply(context)

    assertThat(counts[Operations.COLOR_EXPRESSIONS]).isEqualTo(2)
    assertThat(outValueBefore).isWithin(1e-5f).of(0.75f)
    assertThat(hsvOp.mOutValue).isEqualTo(outValueBefore)
    assertThat(hsvOp.mColor1).isEqualTo(color1Before)
    assertThat(hsvOp.mColor2).isEqualTo(color2Before)
    assertThat(context.getColor(42)).isEqualTo(colorBefore)
  }

  @Test
  fun inspect_impulseOperationBeforeAndAfterInit_preservesImpulseProcessAndNestedOps() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 100, height = 100, profiles = 0)
      ImpulseOperation.apply(wb, 1000f, 0f)
      ImpulseProcess.apply(wb)
      NamedVariable.apply(wb, 60, NamedVariable.FLOAT_TYPE, "pulse")
      FloatConstant.apply(wb, 60, 1.0f)
      DrawRect.apply(wb, 0f, 0f, 10f, 10f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    val profile = stubProfile(id = "standard") { SupportLevel.SUPPORTED }

    val preInit = DocumentInspector.inspect(document, profile)
    val context = TerminalRemoteContext().apply { setPaintContext(NoOpPaintContext(this)) }
    document.initializeContext(context)
    val postInit = DocumentInspector.inspect(document, profile)
    val postCounts = postInit.compatibilityReport.diagnostics.associate { it.opcode to it.count }

    assertThat(postInit.totalOperations).isEqualTo(preInit.totalOperations)
    assertThat(postInit.compatibilityReport.diagnostics)
      .isEqualTo(preInit.compatibilityReport.diagnostics)
    assertThat(postCounts[Operations.IMPULSE_START]).isEqualTo(1)
    assertThat(postCounts[Operations.IMPULSE_PROCESS]).isEqualTo(1)
    assertThat(postCounts[Operations.NAMED_VARIABLE]).isEqualTo(1)
    assertThat(postCounts[Operations.DATA_FLOAT]).isEqualTo(1)
    assertThat(postCounts[Operations.DRAW_RECT]).isEqualTo(1)
    assertThat(postInit.namedVariables)
      .containsExactly(NamedVariableInfo(id = 60, name = "pulse", type = NamedVariable.FLOAT_TYPE))
  }

  @Test
  fun inspect_headerAndRootContentDescription_matchesPostInitPrecedence() {
    val document = inflateDocument { wb ->
      Header.apply(
        wb,
        7,
        shortArrayOf(Header.DOC_WIDTH, Header.DOC_CONTENT_DESCRIPTION),
        arrayOf<Any>(300, "Header Description"),
      )
      TextData.apply(wb, 42, "Root Description")
      RootContentDescription.apply(wb, 42)
    }
    val profile = stubProfile(id = "standard") { SupportLevel.SUPPORTED }

    val preInit = DocumentInspector.inspect(document, profile)
    val context = TerminalRemoteContext().apply { setPaintContext(NoOpPaintContext(this)) }
    document.initializeContext(context)
    val postInit = DocumentInspector.inspect(document, profile)

    assertThat(preInit).isEqualTo(postInit)
    assertThat(preInit.apiLevel).isEqualTo(7)
    assertThat(preInit.width).isEqualTo(300)
    assertThat(preInit.height).isEqualTo(256)
    assertThat(preInit.contentDescription).isEqualTo("Root Description")

    // Negative control: malformed negative version with properties must clamp to API level 0.
    val malformedDoc = CoreDocument().apply { operations.add(Header(-1, 0, 0, IntMap<Any>())) }
    assertThat(DocumentInspector.inspect(malformedDoc, profile).apiLevel).isEqualTo(0)
  }

  @Test
  fun inspect_throwingWriteAndNullComponentList_degradesGracefullyWithoutCrash() {
    val document = inflateDocument { wb ->
      writeV8Header(wb, width = 100, height = 100, profiles = 0)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    val box = document.getComponent(2) as BoxLayout
    Component::class.java.getField("mList").set(box, null)
    document.operations.add(
      object : Operation() {
        override fun write(buffer: WireBuffer) {
          error("simulated write failure")
        }

        override fun apply(context: RemoteContext) = Unit

        override fun deepToString(indent: String): String = "ThrowingOp"
      },
    )
    val nullNamedVar =
      NamedVariable::class
        .java
        .getConstructor(
          Int::class.javaPrimitiveType,
          Int::class.javaPrimitiveType,
          String::class.java,
        )
        .newInstance(70, NamedVariable.STRING_TYPE, null)
    val nullTextData =
      TextData(71, "placeholder").also { TextData::class.java.getField("mText").set(it, null) }
    document.operations.add(nullNamedVar)
    document.operations.add(nullTextData)

    val inspection =
      DocumentInspector.inspect(document, stubProfile(id = "standard") { SupportLevel.SUPPORTED })
    val counts = inspection.compatibilityReport.diagnostics.associate { it.opcode to it.count }
    val dump = DocumentInspector.dumpLayoutTree(document)

    assertThat(counts[Operations.HEADER]).isEqualTo(1)
    assertThat(counts[Operations.LAYOUT_ROOT]).isEqualTo(1)
    assertThat(counts[Operations.LAYOUT_BOX]).isEqualTo(1)
    assertThat(counts[Operations.NAMED_VARIABLE]).isEqualTo(1)
    assertThat(counts[Operations.DATA_TEXT]).isEqualTo(1)
    assertThat(inspection.totalOperations).isEqualTo(5)
    assertThat(inspection.namedVariables).isEmpty()
    assertThat(dump)
      .isEqualTo(
        """
        LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=0.0 h=0.0 vis=VISIBLE
          LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=0.0 h=0.0 vis=VISIBLE
        """
          .trimIndent(),
      )
  }
}

private fun inflateDocument(build: (WireBuffer) -> Unit): CoreDocument {
  val wireBuffer = WireBuffer()
  build(wireBuffer)
  val bytes = wireBuffer.buffer.copyOf(wireBuffer.size())
  val composeBuffer = RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes))
  return CoreDocument().apply { initFromBuffer(composeBuffer) }
}

private fun writeV8Header(wb: WireBuffer, width: Int, height: Int, profiles: Int) {
  wb.start(Operations.HEADER)
  wb.writeInt(76283905)
  wb.writeInt(2)
  wb.writeInt(0)
  wb.writeInt(3)
  writeIntProperty(wb, Header.DOC_WIDTH, width)
  writeIntProperty(wb, Header.DOC_HEIGHT, height)
  writeIntProperty(wb, Header.DOC_PROFILES, profiles)
}

private fun writeIntProperty(wb: WireBuffer, key: Short, value: Int) {
  wb.writeShort(key.toInt())
  wb.writeShort(0)
  wb.writeInt(value)
}

private fun writeCoreText(wb: WireBuffer, componentId: Int, textId: Int) {
  CoreText.apply(
    wb,
    componentId,
    -1,
    textId,
    0xFF000000.toInt(),
    -1,
    16f,
    -1f,
    -1f,
    0,
    400f,
    -1,
    CoreText.TEXT_ALIGN_LEFT,
    CoreText.OVERFLOW_CLIP,
    1,
    0f,
    0f,
    1f,
    0,
    0,
    0,
    false,
    false,
    null,
    null,
    false,
    0,
    -1,
  )
}

private fun measureDocument(document: CoreDocument, width: Float, height: Float) {
  val context = TerminalRemoteContext()
  context.setPaintContext(NoOpPaintContext(context))
  document.initializeContext(context)
  document.measure(context, 0f, width, 0f, height)
}

private fun stubProfile(id: String, classify: (Int) -> SupportLevel): TerminalProfile =
  object : TerminalProfile {
    override val id: String = id
    override val capabilities: ProfileCapabilities = ProfileCapabilities(AnsiLevel.TRUECOLOR)

    override fun opcodeSupport(opcode: Int): SupportLevel = classify(opcode)

    override fun createPaintContext(
      context: RemoteContext,
      metrics: TerminalMetrics,
      surface: TerminalSurfaceWriter,
    ): PaintContext = NoOpPaintContext(context)
  }

@Suppress("TooManyFunctions", "LongParameterList") // Required to implement upstream PaintContext.
private class NoOpPaintContext(context: RemoteContext) : PaintContext(context) {
  override fun drawBitmap(
    id: Int,
    srcLeft: Int,
    srcTop: Int,
    srcRight: Int,
    srcBottom: Int,
    dstLeft: Int,
    dstTop: Int,
    dstRight: Int,
    dstBottom: Int,
    cdId: Int,
  ) = Unit

  override fun scale(scaleX: Float, scaleY: Float) = Unit

  override fun translate(translateX: Float, translateY: Float) = Unit

  override fun drawArc(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = Unit

  override fun drawSector(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    startAngle: Float,
    sweepAngle: Float,
  ) = Unit

  override fun drawBitmap(id: Int, left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun drawCircle(centerX: Float, centerY: Float, radius: Float) = Unit

  override fun drawLine(x1: Float, y1: Float, x2: Float, y2: Float) = Unit

  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun drawPath(id: Int, start: Float, end: Float) = Unit

  override fun drawRect(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun savePaint() = Unit

  override fun restorePaint() = Unit

  override fun replacePaint(paint: PaintBundle) = Unit

  override fun drawRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    radiusX: Float,
    radiusY: Float,
  ) = Unit

  override fun drawTextOnPath(textId: Int, pathId: Int, hOffset: Float, vOffset: Float) = Unit

  override fun getTextBounds(
    textId: Int,
    start: Int,
    end: Int,
    flags: Int,
    bounds: FloatArray,
  ) {
    bounds[0] = 0f
    bounds[1] = 0f
    bounds[2] = 0f
    bounds[3] = 0f
  }

  override fun layoutComplexText(
    textId: Int,
    start: Int,
    end: Int,
    alignment: Int,
    overflow: Int,
    maxLines: Int,
    maxWidth: Float,
    maxHeight: Float,
    letterSpacing: Float,
    lineHeightAdd: Float,
    lineHeightMultiplier: Float,
    lineBreakStrategy: Int,
    hyphenationFrequency: Int,
    justificationMode: Int,
    underline: Boolean,
    strikethrough: Boolean,
    flags: Int,
  ): RcPlatformServices.ComputedTextLayout? = null

  override fun drawTextRun(
    textId: Int,
    start: Int,
    end: Int,
    contextStart: Int,
    contextEnd: Int,
    x: Float,
    y: Float,
    rtl: Boolean,
  ) = Unit

  override fun drawComplexText(textLayout: RcPlatformServices.ComputedTextLayout?) = Unit

  override fun drawTweenPath(path1Id: Int, path2Id: Int, tween: Float, start: Float, end: Float) =
    Unit

  override fun tweenPath(out: Int, path1: Int, path2: Int, tween: Float) = Unit

  override fun combinePath(out: Int, path1: Int, path2: Int, operation: Byte) = Unit

  override fun applyPaint(paintData: PaintBundle) = Unit

  override fun matrixScale(scaleX: Float, scaleY: Float, centerX: Float, centerY: Float) = Unit

  override fun matrixTranslate(translateX: Float, translateY: Float) = Unit

  override fun matrixSkew(skewX: Float, skewY: Float) = Unit

  override fun matrixRotate(rotate: Float, pivotX: Float, pivotY: Float) = Unit

  override fun matrixSave() = Unit

  override fun matrixRestore() = Unit

  override fun clipRect(left: Float, top: Float, right: Float, bottom: Float) = Unit

  override fun roundedClipRect(
    width: Float,
    height: Float,
    topStart: Float,
    topEnd: Float,
    bottomStart: Float,
    bottomEnd: Float,
  ) = Unit

  override fun clipPath(pathId: Int, regionOp: Int) = Unit

  override fun reset() = Unit

  override fun startGraphicsLayer(w: Int, h: Int) = Unit

  override fun setGraphicsLayer(attributes: HashMap<Int, Any>) = Unit

  override fun endGraphicsLayer() = Unit

  override fun getText(textId: Int): String = ""

  override fun matrixFromPath(pathId: Int, fraction: Float, vOffset: Float, flags: Int) = Unit

  override fun drawToBitmap(bitmapId: Int, mode: Int, color: Int) = Unit
}
