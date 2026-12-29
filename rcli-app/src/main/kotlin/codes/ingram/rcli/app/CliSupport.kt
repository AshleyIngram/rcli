package codes.ingram.rcli.app

import androidx.compose.remote.core.RemoteClock
import codes.ingram.rcli.core.context.BitmapLoader
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.kitty.KittyFrameEmitter
import codes.ingram.rcli.kitty.KittyFrameEmitterConfig
import codes.ingram.rcli.kitty.KittyTerminalProfile
import codes.ingram.rcli.lib.FrameEmitterFactory
import codes.ingram.rcli.lib.RcliPlayer
import com.github.ajalt.clikt.core.CliktError
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset

internal val NO_OP_BITMAP_LOADER: BitmapLoader = BitmapLoader { _, _, _, _, _ -> null }

internal fun cliError(message: String, cause: Exception): CliktError =
  CliktError(message = message, cause = cause, statusCode = 1, printError = true)

internal fun readDocumentBytes(file: Path): ByteArray =
  try {
    Files.readAllBytes(file)
  } catch (e: IOException) {
    throw cliError(
      message = "Failed to read '$file': ${e.message ?: e.javaClass.simpleName}",
      cause = e,
    )
  }

/**
 * Runs [block] with `System.out` pointing at standard error. Upstream prints a document's debug
 * messages there while loading and drawing, which would land in a command's own output.
 */
internal inline fun <T> withDebugOutputOnStderr(block: () -> T): T {
  val standardOutput = System.out
  System.setOut(System.err)
  try {
    return block()
  } finally {
    System.setOut(standardOutput)
  }
}

internal fun createKittyPlayer(clock: RemoteClock): RcliPlayer {
  val kittyProfile = KittyTerminalProfile()
  return RcliPlayer.custom(
    profile = kittyProfile,
    emitterFactory =
      FrameEmitterFactory { viewport ->
        KittyFrameEmitter(
          KittyFrameEmitterConfig(
            ansiLevel = kittyProfile.capabilities.ansiLevel,
            originCol = viewport.originCol,
            originRow = viewport.originRow,
            inlineMode = viewport.inlineMode,
            extendedUnderlines = kittyProfile.capabilities.extendedUnderlines,
            synchronizedOutput = kittyProfile.capabilities.synchronizedOutput,
            variableTextSizing = kittyProfile.capabilities.variableTextSizing,
            allowFractionalTextSizing = kittyProfile.allowFractionalTextSizing,
          ),
        )
      },
    clock = clock,
  )
}

internal fun formatPlainGrid(grid: CellGridSnapshot): String = buildString {
  for (row in 0 until grid.rows) {
    if (row > 0) append('\n')
    for (col in 0 until grid.columns) {
      val cell = grid[col, row]
      if (!cell.isContinuation) {
        append(sanitizePlainGrapheme(cell.grapheme))
      }
    }
  }
}

private fun sanitizePlainGrapheme(grapheme: String): String {
  var hasControl = false
  for (ch in grapheme) {
    if (ch.code < 0x20 || ch.code == 0x7F) {
      hasControl = true
      break
    }
  }
  if (!hasControl) return grapheme
  return buildString(grapheme.length) {
    for (ch in grapheme) {
      append(if (ch.code < 0x20 || ch.code == 0x7F) ' ' else ch)
    }
  }
}

internal class ManualRemoteClock(initialMillis: Long = 0L) : RemoteClock {
  private var currentMillis: Long = initialMillis

  fun setMillis(millis: Long) {
    currentMillis = millis
  }

  override fun millis(): Long = currentMillis

  override fun nanoTime(): Long {
    val maxMillis = Long.MAX_VALUE / NANOS_PER_MILLI
    return currentMillis.coerceIn(-maxMillis, maxMillis) * NANOS_PER_MILLI
  }

  override fun getZoneId(): String = "UTC"

  override fun snapshot(millis: Long?): RemoteClock.TimeSnapshot {
    val targetMillis = millis ?: currentMillis
    val zdt = Instant.ofEpochMilli(targetMillis).atZone(ZoneOffset.UTC)
    return object : RemoteClock.TimeSnapshot {
      override fun getMillis(): Long = targetMillis

      override fun getYear(): Int = zdt.year

      override fun getMonth(): Int = zdt.monthValue

      override fun getDayOfMonth(): Int = zdt.dayOfMonth

      override fun getDayOfYear(): Int = zdt.dayOfYear

      override fun getHour(): Int = zdt.hour

      override fun getMinute(): Int = zdt.minute

      override fun getSecond(): Int = zdt.second

      override fun getMillisOfSecond(): Int = Math.floorMod(targetMillis, MILLIS_PER_SECOND).toInt()

      override fun getDayOfWeek(): Int = zdt.dayOfWeek.value

      override fun getOffsetSeconds(): Int = 0
    }
  }

  private companion object {
    private const val MILLIS_PER_SECOND: Long = 1_000L
    private const val NANOS_PER_MILLI: Long = 1_000_000L
  }
}
