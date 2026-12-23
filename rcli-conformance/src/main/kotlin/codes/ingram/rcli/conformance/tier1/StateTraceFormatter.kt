package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.operations.Utils
import java.util.Locale

/** Metadata for a variable registered via `RemoteContext.loadVariableName`. */
data class NamedVariableEntry(val name: String, val id: Int, val type: Int)

/** Immutable record of a `RemoteContext.runAction` invocation. */
data class RecordedHostAction(val id: Int, val metadata: String)

/** Immutable record of a `RemoteContext.runNamedAction` invocation. */
data class RecordedNamedAction(val id: Int, val name: String?, val value: Any?)

/** Immutable record of a `RemoteContext.addClickArea` registration. */
data class RecordedClickArea(
  val id: Int,
  val contentDescription: String?,
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
  val metadata: String?,
)

/** Immutable metadata record of a `RemoteContext.loadBitmap` invocation. */
data class RecordedBitmap(
  val imageId: Int,
  val encoding: Short,
  val type: Short,
  val width: Int,
  val height: Int,
  val byteSize: Int,
)

/**
 * Formats tracked RemoteCompose variable, text, and color state into a deterministic,
 * locale-independent single-line trace for Tier 1 differential conformance comparisons.
 */
object StateTraceFormatter {
  /**
   * Formats [frame] with sorted entries in canonical order: `frame <n> var:<id>=<val>
   * text:<id>="<escaped>" color:<id>=#AARRGGBB`.
   */
  fun formatStateTrace(
    frame: Int,
    variables: Map<Int, Number>,
    texts: Map<Int, String>,
    colors: Map<Int, Int>,
  ): String {
    require(frame >= 0) { "frame must be non-negative, was $frame" }
    val sb = StringBuilder().append("frame ").append(frame)
    for (id in variables.keys.sorted()) {
      sb.append(" var:").append(id).append('=').append(formatNumber(variables.getValue(id)))
    }
    for (id in texts.keys.sorted()) {
      sb.append(" text:").append(id).append('=').append(quoteAndEscape(texts.getValue(id)))
    }
    for (id in colors.keys.sorted()) {
      sb.append(" color:").append(id).append('=').append(formatColor(colors.getValue(id)))
    }
    return sb.toString()
  }

  /** Canonicalizes IEEE-754 `-0.0f` to `0.0f` so traces never diverge on zero sign. */
  internal fun canonicalFloat(value: Float): Float = if (value == 0.0f) 0.0f else value

  internal fun formatColor(argb: Int): String = String.format(Locale.ROOT, "#%08X", argb)

  private fun formatNumber(value: Number): String =
    when (value) {
      is Float ->
        if (Utils.isNanId(value)) "NaN(id=${Utils.idFromNan(value)})"
        else canonicalFloat(value).toString()
      is Double -> (if (value == 0.0) 0.0 else value).toString()
      else -> value.toString()
    }

  internal fun quoteAndEscape(raw: String): String =
    buildString(raw.length + 2) {
      append('"')
      for (ch in raw) {
        when {
          ch == '\\' -> append("\\\\")
          ch == '"' -> append("\\\"")
          ch == '\n' -> append("\\n")
          ch == '\r' -> append("\\r")
          ch == '\t' -> append("\\t")
          ch.code < FIRST_PRINTABLE_ASCII -> append(String.format(Locale.ROOT, "\\u%04X", ch.code))
          else -> append(ch)
        }
      }
      append('"')
    }

  private const val FIRST_PRINTABLE_ASCII = 0x20
}
