package codes.ingram.rcli.core.player

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.ColorConstant
import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.DrawRect
import androidx.compose.remote.core.operations.FloatConstant
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.WakeIn
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.types.IntegerConstant
import androidx.compose.remote.core.types.LongConstant
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TerminalDocumentPlayerTest {
  @Test
  fun load_emptyOrMalformedBytes_throwsIllegalArgumentAndPreservesPreviousDocument() {
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile)
    val validBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      FloatConstant.apply(wb, 42, 7.5f)
      DrawRect.apply(wb, 0f, 0f, 16f, 16f)
    }

    val report = player.load(validBytes)
    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    assertThat(report.totalOperations).isEqualTo(3)
    assertThat(player.snapshotState()[42]).isEqualTo(7.5f)

    assertFailsWith<IllegalArgumentException> { player.load(byteArrayOf()) }
    assertFailsWith<IllegalArgumentException> { player.load(byteArrayOf(0)) }
    assertFailsWith<IllegalArgumentException> { player.load(byteArrayOf(0xFF.toByte())) }
    assertFailsWith<IllegalArgumentException> {
      player.load(byteArrayOf(Operations.CONTAINER_END.toByte()))
    }

    // Previous document and rendering must remain completely intact after failed loads.
    assertThat(player.snapshotState()[42]).isEqualTo(7.5f)
    val result = player.renderFrame()
    assertThat(result.frame.grid[0, 0]).isEqualTo(Cell("R"))
  }

  @Test
  fun load_withDeterministicClock_preservesClockIdentityAndAdvancesTimeAcrossFrames() {
    val clock = FakeTestClock(initialMillis = 1_700_000_001_250L)
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile = profile, clock = clock)
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 80, height = 40)
      FloatExpression.apply(wb, 50, floatArrayOf(RemoteContext.FLOAT_TIME_IN_SEC), null)
    }

    player.setViewport(TerminalMetrics(columns = 10, rows = 4))
    player.load(bytes)

    assertThat(player.activeContext?.clock).isSameInstanceAs(clock)
    assertThat(player.activeDocument?.clock).isSameInstanceAs(clock)

    val first = player.renderFrame()
    assertThat(player.activeContext?.clock).isSameInstanceAs(clock)
    assertThat(player.activeDocument?.clock).isSameInstanceAs(clock)
    assertThat(first.needsRepaint).isTrue()
    assertThat(first.nextWakeDelayMs).isEqualTo(752L)
    assertThat(player.snapshotState()[RemoteContext.ID_ANIMATION_TIME]).isEqualTo(0f)
    val sec1 = player.activeContext!!.getFloat(RemoteContext.ID_TIME_IN_SEC)
    val cont1 = player.activeContext!!.getFloat(RemoteContext.ID_CONTINUOUS_SEC)

    clock.advanceBy(2_500L)
    val second = player.renderFrame()
    val sec2 = player.activeContext!!.getFloat(RemoteContext.ID_TIME_IN_SEC)
    val cont2 = player.activeContext!!.getFloat(RemoteContext.ID_CONTINUOUS_SEC)
    assertThat(sec2 - sec1).isWithin(0.01f).of(2.0f)
    assertThat(cont2 - cont1).isWithin(0.01f).of(2.5f)
    assertThat(player.snapshotState()[RemoteContext.ID_ANIMATION_TIME]).isEqualTo(2.5f)
    assertThat(second.needsRepaint).isTrue()
    assertThat(second.nextWakeDelayMs).isEqualTo(252L)
  }

  @Test
  fun renderFrame_beforeLoadOrBeforeViewport_throwsIllegalState() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val validBytes = encodeDocument { wb -> writeV8Header(wb, width = 80, height = 40) }

    assertFailsWith<IllegalStateException> { player.dumpLayoutTree() }
    assertFailsWith<IllegalStateException> { player.snapshotState() }
    assertFailsWith<IllegalStateException> { player.renderFrame() }

    player.setViewport(TerminalMetrics(columns = 10, rows = 4))
    assertFailsWith<IllegalStateException> { player.dumpLayoutTree() }
    assertFailsWith<IllegalStateException> { player.snapshotState() }
    assertFailsWith<IllegalStateException> { player.renderFrame() }

    val loadOnlyPlayer = TerminalDocumentPlayer(RecordingProfile())
    loadOnlyPlayer.load(validBytes)
    assertThat(loadOnlyPlayer.dumpLayoutTree()).isEmpty()
    assertThat(loadOnlyPlayer.snapshotState()[RemoteContext.ID_API_LEVEL])
      .isEqualTo(CoreDocument.getDocumentApiLevel().toFloat())
    assertFailsWith<IllegalStateException> { loadOnlyPlayer.renderFrame() }
  }

  @Test
  fun renderFrame_staticContinuousAndPaintRequestedRepaint_schedulesAndClearsFlags() {
    val clock = FakeTestClock(initialMillis = 10_000L)
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile = profile, clock = clock)
    val staticBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 80, height = 40)
      DrawRect.apply(wb, 0f, 0f, 8f, 16f)
    }
    player.setViewport(TerminalMetrics(columns = 10, rows = 4))
    player.load(staticBytes)

    val idle = player.renderFrame()
    assertThat(idle.needsRepaint).isFalse()
    assertThat(idle.nextWakeDelayMs).isNull()
    assertThat(profile.lastPaintContext!!.endFrameCalls).isEqualTo(1)
    assertThat(profile.lastPaintContext!!.resetCalls).isAtLeast(1)

    // Request repaint on next paint only; verify flag is cleared afterward so it does not leak.
    profile.lastPaintContext!!.requestRepaintOnNextDraw = true
    val dirty = player.renderFrame()
    assertThat(dirty.needsRepaint).isTrue()
    assertThat(dirty.nextWakeDelayMs).isEqualTo(0L)
    assertThat(profile.lastPaintContext!!.doesNeedsRepaint()).isFalse()
    assertThat(profile.lastPaintContext!!.endFrameCalls).isEqualTo(2)

    val cleanAgain = player.renderFrame()
    assertThat(cleanAgain.needsRepaint).isFalse()
    assertThat(cleanAgain.nextWakeDelayMs).isNull()

    // Continuous time listener yields immediate next-frame wake delay (0L).
    val continuousBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 80, height = 40)
      FloatExpression.apply(wb, 60, floatArrayOf(RemoteContext.FLOAT_CONTINUOUS_SEC), null)
    }
    player.load(continuousBytes)
    val continuousResult = player.renderFrame()
    assertThat(continuousResult.needsRepaint).isTrue()
    assertThat(continuousResult.nextWakeDelayMs).isEqualTo(0L)
  }

  @Test
  fun renderFrame_wakeInAndPaintReset_resetsEachFrameAndHonorsPositiveWakeOnly() {
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile = profile, clock = FakeTestClock(5_000L))
    player.setViewport(TerminalMetrics(columns = 10, rows = 4))

    val wakeBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 80, height = 40)
      WakeIn.apply(wb, 0.25f)
      DrawRect.apply(wb, 0f, 0f, 8f, 16f)
    }
    player.load(wakeBytes)
    val first = player.renderFrame()
    val resetAfterFirst = profile.lastPaintContext!!.resetCalls
    assertThat(first.needsRepaint).isTrue()
    assertThat(first.nextWakeDelayMs).isEqualTo(250L)

    player.renderFrame()
    assertThat(profile.lastPaintContext!!.resetCalls).isGreaterThan(resetAfterFirst)

    // Negative control: negative WakeIn must never produce a negative delay or throw.
    val negativeWakeBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 80, height = 40)
      WakeIn.apply(wb, -1f)
    }
    player.load(negativeWakeBytes)
    val negativeWakeResult = player.renderFrame()
    assertThat(negativeWakeResult.needsRepaint).isFalse()
    assertThat(negativeWakeResult.nextWakeDelayMs).isNull()
  }

  @Test
  fun setViewport_beforeAndAfterLoad_appliesGeometryAndTriggersRemeasure() {
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile)
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 100, height = 100)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      WidthModifierOperation.apply(wb, 1, 1f) // MATCH_PARENT
      HeightModifierOperation.apply(wb, 1, 1f) // MATCH_PARENT
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    val metricsA =
      TerminalMetrics(columns = 10, rows = 4, cellPixelWidth = 8f, cellPixelHeight = 16f)
    player.setViewport(metricsA)
    player.load(bytes)
    val frameA = player.renderFrame().frame

    assertThat(frameA.grid.columns).isEqualTo(10)
    assertThat(frameA.grid.rows).isEqualTo(4)
    assertThat(player.activeContext?.density).isEqualTo(metricsA.density)
    assertThat(player.dumpLayoutTree())
      .contains("LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=80.0 h=64.0")

    val metricsB =
      TerminalMetrics(columns = 20, rows = 6, cellPixelWidth = 10f, cellPixelHeight = 20f)
    player.setViewport(metricsB)
    val frameB = player.renderFrame().frame

    assertThat(frameB.grid.columns).isEqualTo(20)
    assertThat(frameB.grid.rows).isEqualTo(6)
    assertThat(player.activeContext?.density).isEqualTo(metricsB.density)
    assertThat(player.dumpLayoutTree())
      .contains("LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=200.0 h=120.0")
  }

  @Test
  fun setTheme_beforeAndAfterLoad_switchesColorThemesAndThemedSections() {
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile)
    val lightColor = 0xFFEEEEEE.toInt()
    val darkColor = 0xFF111111.toInt()
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 64)
      TextData.apply(wb, 42, "surface")
      ColorTheme.apply(wb, 43, 42, 0, 0, lightColor, darkColor)
      Theme.apply(wb, Theme.LIGHT)
      DrawRect.apply(wb, 0f, 0f, 8f, 16f) // col 0
      Theme.apply(wb, Theme.DARK)
      DrawRect.apply(wb, 8f, 0f, 16f, 16f) // col 1
      Theme.apply(wb, Theme.UNSPECIFIED)
    }

    player.setTheme(TerminalTheme.LIGHT)
    player.setViewport(TerminalMetrics(columns = 4, rows = 2))
    player.load(bytes)

    assertThat(player.activeContext?.getColor(43)).isEqualTo(lightColor)
    val lightFrame = player.renderFrame().frame
    assertThat(lightFrame.grid[0, 0]).isEqualTo(Cell("R"))
    assertThat(lightFrame.grid[1, 0])
      .isEqualTo(Cell.EMPTY) // negative control: DARK section skipped

    player.setTheme(TerminalTheme.DARK)
    assertThat(player.activeContext?.getColor(43)).isEqualTo(darkColor)
    val darkFrame = player.renderFrame().frame
    assertThat(darkFrame.grid[0, 0])
      .isEqualTo(Cell.EMPTY) // negative control: LIGHT section skipped
    assertThat(darkFrame.grid[1, 0]).isEqualTo(Cell("R"))

    player.setTheme(TerminalTheme.UNKNOWN)
    assertThat(player.activeContext?.theme).isEqualTo(Theme.UNSPECIFIED)
    val unknownFrame = player.renderFrame().frame
    assertThat(unknownFrame.grid[0, 0]).isEqualTo(Cell("R"))
    assertThat(unknownFrame.grid[1, 0]).isEqualTo(Cell("R"))
  }

  @Test
  fun setVariableOverride_supportedTypesClearAndReload_appliesClearsAndRejectsInvalid() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val bitmap = DecodedBitmap(1, 1, intArrayOf(0xFF123456.toInt()))
    val red = TerminalColor.Rgb.of(255, 0, 0)
    val blue = TerminalColor.Rgb.of(0, 0, 255)
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 80, height = 40)
      NamedVariable.apply(wb, 42, NamedVariable.STRING_TYPE, "title")
      TextData.apply(wb, 42, "defaultTitle")
      NamedVariable.apply(wb, 43, NamedVariable.FLOAT_TYPE, "progress")
      FloatConstant.apply(wb, 43, 0.25f)
      NamedVariable.apply(wb, 44, NamedVariable.INT_TYPE, "count")
      IntegerConstant.apply(wb, 44, 1)
      NamedVariable.apply(wb, 45, NamedVariable.INT_TYPE, "enabled")
      IntegerConstant.apply(wb, 45, 0)
      NamedVariable.apply(wb, 46, NamedVariable.LONG_TYPE, "stamp")
      LongConstant.apply(wb, 46, 100L)
      NamedVariable.apply(wb, 47, NamedVariable.COLOR_TYPE, "accent")
      ColorConstant.apply(wb, 47, 0xFF00FF00.toInt())
      NamedVariable.apply(wb, 48, NamedVariable.COLOR_TYPE, "secondary")
      ColorConstant.apply(wb, 48, 0xFFAAAAAA.toInt())
      NamedVariable.apply(wb, 49, NamedVariable.IMAGE_TYPE, "icon")
    }

    // Configure overrides BEFORE load().
    player.setVariableOverride("title", "overrideTitle")
    player.setVariableOverride("progress", 0.9f)
    player.setVariableOverride("count", 42)
    player.setVariableOverride("enabled", true)
    player.setVariableOverride("stamp", 999L)
    player.setVariableOverride("accent", red)
    player.setVariableOverride("secondary", blue)
    player.setVariableOverride("icon", bitmap)

    player.load(bytes)
    val ctx = player.activeContext!!
    assertThat(ctx.getText(42)).isEqualTo("overrideTitle")
    assertThat(ctx.getFloat(43)).isEqualTo(0.9f)
    assertThat(ctx.getInteger(44)).isEqualTo(42)
    assertThat(ctx.getInteger(45)).isEqualTo(1)
    assertThat(ctx.getLong(46)).isEqualTo(999L)
    assertThat(ctx.getColor(47)).isEqualTo(red.argb)
    assertThat(ctx.getColor(48)).isEqualTo(blue.argb)
    assertThat(ctx.getBitmap(49)).isEqualTo(bitmap)

    // Clear accent color while keeping secondary color locked, and clear title/progress/stamp.
    player.clearVariableOverride("accent")
    player.clearVariableOverride("title")
    player.clearVariableOverride("progress")
    player.clearVariableOverride("stamp")
    player.clearVariableOverride("unknownName") // safe no-op

    ctx.loadColor(47, 0xFF112233.toInt())
    ctx.loadColor(48, 0xFF445566.toInt())
    ctx.loadText(42, "restoredTitle")
    ctx.loadFloat(43, 0.5f)
    assertThat(ctx.getColor(47)).isEqualTo(0xFF112233.toInt())
    assertThat(ctx.getColor(48)).isEqualTo(blue.argb) // secondary stays overridden!
    assertThat(ctx.getText(42)).isEqualTo("restoredTitle")
    assertThat(ctx.getFloat(43)).isEqualTo(0.5f)

    // Reloading must NOT resurrect cleared overrides, while still preserving surviving ones.
    player.load(bytes)
    val reloaded = player.activeContext!!
    assertThat(reloaded.getText(42)).isEqualTo("defaultTitle")
    assertThat(reloaded.getFloat(43)).isEqualTo(0.25f)
    assertThat(reloaded.getLong(46)).isEqualTo(100L)
    assertThat(reloaded.getColor(47)).isEqualTo(0xFF00FF00.toInt())
    assertThat(reloaded.getInteger(44)).isEqualTo(42)
    assertThat(reloaded.getColor(48)).isEqualTo(blue.argb)

    // Negative controls: blank names and unsupported value types fail fast.
    assertFailsWith<IllegalArgumentException> { player.setVariableOverride("   ", "v") }
    assertFailsWith<IllegalArgumentException> { player.clearVariableOverride("") }
    assertFailsWith<IllegalArgumentException> { player.setVariableOverride("x", 1.25) }
    assertFailsWith<IllegalArgumentException> {
      player.setVariableOverride("x", TerminalColor.Default)
    }
    assertFailsWith<IllegalArgumentException> { player.setVariableOverride("x", Any()) }
  }

  @Test
  fun clearVariableOverride_longAndColorActiveContext_clearsWithoutResurrection() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val red = TerminalColor.Rgb.of(255, 0, 0)
    val blue = TerminalColor.Rgb.of(0, 0, 255)
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 80, height = 40)
      NamedVariable.apply(wb, 46, NamedVariable.LONG_TYPE, "stamp")
      LongConstant.apply(wb, 46, 100L)
      NamedVariable.apply(wb, 47, NamedVariable.COLOR_TYPE, "accent")
      ColorConstant.apply(wb, 47, 0xFF00FF00.toInt())
      NamedVariable.apply(wb, 48, NamedVariable.COLOR_TYPE, "secondary")
      ColorConstant.apply(wb, 48, 0xFFAAAAAA.toInt())
    }

    player.setVariableOverride("stamp", 999L)
    player.setVariableOverride("accent", red)
    player.setVariableOverride("secondary", blue)
    player.load(bytes)

    val ctx = player.activeContext!!
    assertThat(ctx.getLong(46)).isEqualTo(999L)
    assertThat(ctx.getColor(47)).isEqualTo(red.argb)
    assertThat(ctx.getColor(48)).isEqualTo(blue.argb)

    // Clearing Long unblocks subsequent LongConstant updates immediately on the active context.
    player.clearVariableOverride("stamp")
    ctx.putObject(46, LongConstant(46, 555L))
    ctx.loadVariableName("stamp", 46, NamedVariable.LONG_TYPE)
    assertThat(ctx.getLong(46)).isEqualTo(555L)

    // Clearing Color removes pending entry so re-registering does NOT resurrect red,
    // while sibling color override "secondary" remains active.
    player.clearVariableOverride("accent")
    ctx.loadColor(47, 0xFF112233.toInt())
    ctx.loadVariableName("accent", 47, NamedVariable.COLOR_TYPE)
    assertThat(ctx.getColor(47)).isEqualTo(0xFF112233.toInt())

    ctx.loadColor(48, 0xFF445566.toInt())
    ctx.loadVariableName("secondary", 48, NamedVariable.COLOR_TYPE)
    assertThat(ctx.getColor(48)).isEqualTo(blue.argb)

    // Switching override type on the same name clears the previous Long/Color lock on live context.
    player.setVariableOverride("stamp", 777L)
    assertThat(ctx.getLong(46)).isEqualTo(777L)
    player.setVariableOverride("stamp", 12)
    ctx.putObject(46, LongConstant(46, 333L))
    assertThat(ctx.getLong(46)).isEqualTo(333L)
  }

  @Test
  fun renderFrame_nonMatchParentResizeAndDensityChange_snapsWithoutSpuriousAnimation() {
    val clock = FakeTestClock(initialMillis = 1_000L)
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile = profile, clock = clock)
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 200, height = 200)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 200f)
      HeightModifierOperation.apply(wb, 0, 200f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = 8f, cellPixelHeight = 16f),
    )
    player.load(bytes)

    val frame1 = player.renderFrame()
    assertThat(frame1.needsRepaint).isFalse()
    assertThat(frame1.nextWakeDelayMs).isNull()
    assertThat(profile.lastPaintContext!!.lastPaintAnimationEnabled).isFalse()
    assertThat(player.activeContext!!.isAnimationEnabled).isTrue()
    assertThat(player.dumpLayoutTree())
      .contains("LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=640.0 h=384.0 vis=VISIBLE")
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=200.0 h=200.0 vis=VISIBLE")

    // Non-resize frame keeps animations enabled during paint and bounds stable.
    clock.advanceBy(16L)
    val frame2 = player.renderFrame()
    assertThat(frame2.needsRepaint).isFalse()
    assertThat(frame2.nextWakeDelayMs).isNull()
    assertThat(profile.lastPaintContext!!.lastPaintAnimationEnabled).isTrue()
    assertThat(player.dumpLayoutTree())
      .contains("LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=640.0 h=384.0 vis=VISIBLE")

    // Viewport resize snaps immediately on the resized frame with zero spurious animation.
    clock.advanceBy(16L)
    player.setViewport(
      TerminalMetrics(columns = 20, rows = 10, cellPixelWidth = 8f, cellPixelHeight = 16f),
    )
    val frame3 = player.renderFrame()
    assertThat(frame3.needsRepaint).isFalse()
    assertThat(frame3.nextWakeDelayMs).isNull()
    assertThat(profile.lastPaintContext!!.lastPaintAnimationEnabled).isFalse()
    assertThat(player.activeContext!!.isAnimationEnabled).isTrue()
    assertThat(player.dumpLayoutTree())
      .contains("LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=160.0 h=160.0 vis=VISIBLE")

    // Density-only change (identical pixel dimensions) also triggers immediate snap.
    clock.advanceBy(16L)
    player.setViewport(
      TerminalMetrics(
        columns = 20,
        rows = 10,
        cellPixelWidth = 8f,
        cellPixelHeight = 16f,
        density = 2.0f,
      ),
    )
    val frame4 = player.renderFrame()
    assertThat(frame4.needsRepaint).isFalse()
    assertThat(frame4.nextWakeDelayMs).isNull()
    assertThat(profile.lastPaintContext!!.lastPaintAnimationEnabled).isFalse()
    assertThat(player.activeContext!!.density).isEqualTo(2.0f)
    assertThat(player.activeContext!!.isAnimationEnabled).isTrue()
  }

  @Test
  fun load_truncatedAllZeroAndCompressedStreams_validatesAndPreservesPreviousDocument() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val validBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      FloatConstant.apply(wb, 42, 9.5f)
      TextData.apply(wb, 43, "compressed-ok")
      DrawRect.apply(wb, 0f, 0f, 16f, 16f)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(validBytes)
    assertThat(player.snapshotState()[42]).isEqualTo(9.5f)

    // Mid-operation truncation exercises the wireBuffer.index <= wireBuffer.size() guard.
    assertFailsWith<IllegalArgumentException> {
      player.load(validBytes.copyOf(validBytes.size - 4))
    }
    // All-zero 29N-byte legacy-sized buffers and zero/negative header versions must be rejected.
    assertFailsWith<IllegalArgumentException> { player.load(ByteArray(29)) }
    assertFailsWith<IllegalArgumentException> { player.load(ByteArray(58)) }
    val zeroMajorV7 = encodeDocument { wb ->
      wb.start(Operations.HEADER)
      wb.writeInt(0x048C0000)
      wb.writeInt(1)
      wb.writeInt(0)
      wb.writeInt(0)
    }
    assertFailsWith<IllegalArgumentException> { player.load(zeroMajorV7) }
    val negativeMajorLegacy = encodeDocument { wb ->
      wb.start(Operations.HEADER)
      wb.writeInt(-1)
      wb.writeInt(0)
      wb.writeInt(0)
      wb.writeInt(100)
      wb.writeInt(100)
      wb.writeLong(0L)
    }
    assertFailsWith<IllegalArgumentException> { player.load(negativeMajorLegacy) }

    // Previous document remains completely intact after all rejected loads.
    assertThat(player.snapshotState()[42]).isEqualTo(9.5f)
    assertThat(player.renderFrame().frame.grid[0, 0]).isEqualTo(Cell("R"))

    // DEFLATE-compressed document round-trips cleanly.
    val compressed = Header.compressDocument(validBytes, validBytes.size)
    val compressedReport = player.load(compressed)
    assertThat(compressedReport.totalOperations).isEqualTo(4)
    assertThat(player.snapshotState()[42]).isEqualTo(9.5f)
    assertThat(player.activeContext!!.getText(43)).isEqualTo("compressed-ok")
    assertThat(player.renderFrame().frame.grid[0, 0]).isEqualTo(Cell("R"))

    // Negative controls: truncated & corrupted compressed streams fail and preserve loaded doc.
    assertFailsWith<IllegalArgumentException> {
      player.load(compressed.copyOf(compressed.size - 4))
    }
    val corruptedCompressed = compressed.copyOf()
    corruptedCompressed[corruptedCompressed.lastIndex] =
      (corruptedCompressed.last().toInt() xor 0xFF).toByte()
    assertFailsWith<IllegalArgumentException> { player.load(corruptedCompressed) }
    assertThat(player.snapshotState()[42]).isEqualTo(9.5f)
    assertThat(player.renderFrame().frame.grid[0, 0]).isEqualTo(Cell("R"))
  }

  @Test
  fun setViewport_createPaintContextThrows_preservesPreviousViewportAtomically() {
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile)
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      DrawRect.apply(wb, 0f, 0f, 8f, 16f)
    }

    val initialMetrics = TerminalMetrics(columns = 10, rows = 4)
    player.setViewport(initialMetrics)
    player.load(bytes)
    val initialPaintContext = profile.lastPaintContext!!
    val beforeFrame = player.renderFrame().frame
    assertThat(beforeFrame.grid.columns).isEqualTo(10)
    assertThat(beforeFrame.grid.rows).isEqualTo(4)
    assertThat(beforeFrame.grid[0, 0]).isEqualTo(Cell("R"))

    profile.failNextCreatePaintContext = true
    assertFailsWith<IllegalStateException> {
      player.setViewport(TerminalMetrics(columns = 30, rows = 12))
    }

    // Metrics, surface, paintContext, and rendering must remain untouched on the initial viewport.
    assertThat(profile.lastPaintContext).isSameInstanceAs(initialPaintContext)
    assertThat(player.activeContext!!.mWidth).isEqualTo(initialMetrics.viewportPixelWidth)
    assertThat(player.activeContext!!.mHeight).isEqualTo(initialMetrics.viewportPixelHeight)
    val afterFrame = player.renderFrame().frame
    assertThat(afterFrame.grid.columns).isEqualTo(10)
    assertThat(afterFrame.grid.rows).isEqualTo(4)
    assertThat(afterFrame.grid[0, 0]).isEqualTo(Cell("R"))
  }

  @Test
  fun renderFrame_responsiveViewportAndDensityExpressions_snapsFrameOneWithoutLeakedAnimation() {
    val clock = FakeTestClock(initialMillis = 1_000L)
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile = profile, clock = clock)
    val smallMetrics =
      TerminalMetrics(columns = 20, rows = 10, cellPixelWidth = 8f, cellPixelHeight = 16f)
    val largeMetrics =
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = 8f, cellPixelHeight = 16f)

    // Initial render at non-header viewport (160x160 d=1 on 640x384 doc) snaps on Frame 1.
    player.setViewport(smallMetrics)
    player.load(encodeResponsiveViewportBoxDocument())
    val initial = player.renderFrame()
    assertThat(initial.needsRepaint).isFalse()
    assertThat(initial.nextWakeDelayMs).isNull()
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=80.0 h=40.0 vis=VISIBLE")

    // Growing resize (160x160 -> 640x384) snaps on Frame 1 and never leaks a post-resize animation.
    clock.advanceBy(16L)
    player.setViewport(largeMetrics)
    val grown = player.renderFrame()
    assertThat(grown.needsRepaint).isFalse()
    assertThat(grown.nextWakeDelayMs).isNull()
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=320.0 h=40.0 vis=VISIBLE")

    for (deltaMs in longArrayOf(16L, 100L)) {
      clock.advanceBy(deltaMs)
      val followUp = player.renderFrame()
      assertThat(followUp.needsRepaint).isFalse()
      assertThat(followUp.nextWakeDelayMs).isNull()
      assertThat(player.dumpLayoutTree())
        .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=320.0 h=40.0 vis=VISIBLE")
    }

    // Shrinking resize (640x384 -> 160x160) snaps immediately on Frame 1.
    clock.advanceBy(16L)
    player.setViewport(smallMetrics)
    val shrunk = player.renderFrame()
    assertThat(shrunk.needsRepaint).isFalse()
    assertThat(shrunk.nextWakeDelayMs).isNull()
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=80.0 h=40.0 vis=VISIBLE")

    // Density-only change (160x160 d=1 -> d=2) snaps immediately on Frame 1.
    clock.advanceBy(16L)
    player.setViewport(smallMetrics.copy(density = 2.0f))
    val dense = player.renderFrame()
    assertThat(dense.needsRepaint).isFalse()
    assertThat(dense.nextWakeDelayMs).isNull()
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=80.0 h=80.0 vis=VISIBLE")

    // Negative control: non-resize state-driven variable change still animates with animations on.
    player.setViewport(largeMetrics)
    player.load(encodeNamedWidthBoxDocument(varName = "boxWidth", initialWidth = 100f))
    assertThat(player.renderFrame().nextWakeDelayMs).isNull()
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=100.0 h=40.0 vis=VISIBLE")

    player.setVariableOverride("boxWidth", 150f)
    clock.advanceBy(16L)
    val triggerFrame = player.renderFrame()
    assertThat(profile.lastPaintContext!!.lastPaintAnimationEnabled).isTrue()
    assertThat(triggerFrame.needsRepaint).isTrue()
    assertThat(triggerFrame.nextWakeDelayMs).isEqualTo(0L)

    clock.advanceBy(16L)
    val animStart = player.renderFrame()
    assertThat(profile.lastPaintContext!!.lastPaintAnimationEnabled).isTrue()
    assertThat(animStart.needsRepaint).isTrue()
    assertThat(animStart.nextWakeDelayMs).isEqualTo(0L)

    clock.advanceBy(1_000L)
    player.renderFrame()
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=150.0 h=40.0 vis=VISIBLE")
  }
}
