package codes.ingram.rcli.app

import codes.ingram.rcli.core.surface.TerminalColor
import com.github.ajalt.clikt.core.UsageError

private const val RGB_HEX_LENGTH: Int = 6
private const val ARGB_HEX_LENGTH: Int = 8
private const val HEX_RADIX: Int = 16
private const val OPAQUE_ALPHA_MASK: Long = 0xFF000000L

/**
 * Parses repeatable CLI `--var name=value` and `--color name=#RRGGBB|#AARRGGBB` flags into a map of
 * typed host variable overrides accepted by `RcliTerminalApp.setVariableOverride` and
 * `EmbeddedRemoteComposeView.setVariable`.
 */
internal fun parseVariableOverrides(
  rawVars: List<String>,
  rawColors: List<String>,
): Map<String, Any> {
  if (rawVars.isEmpty() && rawColors.isEmpty()) return emptyMap()
  val overrides = LinkedHashMap<String, Any>(rawVars.size + rawColors.size)
  for (entry in rawVars) {
    val (name, rawValue) = splitNameValue(entry, "--var")
    overrides[name] = parseTypedValue(name, rawValue)
  }
  for (entry in rawColors) {
    val (name, rawHex) = splitNameValue(entry, "--color")
    overrides[name] = parseColorValue(name, rawHex)
  }
  return overrides
}

private fun splitNameValue(entry: String, flagName: String): Pair<String, String> {
  val eq = entry.indexOf('=')
  if (eq <= 0) {
    throw UsageError("Invalid $flagName '$entry': expected name=value")
  }
  val name = entry.substring(0, eq).trim()
  if (name.isEmpty()) {
    throw UsageError("Invalid $flagName '$entry': variable name must not be blank")
  }
  return name to entry.substring(eq + 1)
}

private fun parseTypedValue(name: String, raw: String): Any {
  val colon = raw.indexOf(':')
  if (colon <= 0) return inferUntypedValue(raw)
  val payload = raw.substring(colon + 1)
  return when (raw.substring(0, colon).lowercase()) {
    "str" -> payload
    "int" -> requireTyped(name, "int", payload, payload.toIntOrNull())
    "long" -> requireTyped(name, "long", payload, payload.toLongOrNull())
    "float" ->
      requireTyped(name, "finite float", payload, payload.toFloatOrNull()?.takeIf { it.isFinite() })
    "bool" -> parseStrictBoolean(name, payload)
    else -> inferUntypedValue(raw)
  }
}

private fun <T : Any> requireTyped(
  name: String,
  typeLabel: String,
  payload: String,
  parsed: T?,
): T = parsed ?: throw UsageError("Invalid $typeLabel --var value for '$name': '$payload'")

private fun parseStrictBoolean(name: String, payload: String): Boolean =
  when {
    payload.equals("true", ignoreCase = true) -> true
    payload.equals("false", ignoreCase = true) -> false
    else -> throw UsageError("Invalid bool --var value for '$name': '$payload'")
  }

private fun inferUntypedValue(raw: String): Any =
  when {
    raw.equals("true", ignoreCase = true) -> true
    raw.equals("false", ignoreCase = true) -> false
    else ->
      raw.toIntOrNull()
        ?: raw.toLongOrNull()
        ?: raw.toFloatOrNull()?.takeIf { it.isFinite() }
        ?: raw
  }

private fun parseColorValue(name: String, rawHex: String): TerminalColor.Rgb {
  val hex = rawHex.trim().removePrefix("#")
  if (hex.length != RGB_HEX_LENGTH && hex.length != ARGB_HEX_LENGTH) {
    throw UsageError("Invalid --color '$rawHex' for '$name': expected #RRGGBB or #AARRGGBB")
  }
  if (!hex.all(::isAsciiHexDigit)) {
    throw UsageError("Invalid --color '$rawHex' for '$name': expected hexadecimal digits")
  }
  val parsed = hex.toLong(HEX_RADIX)
  val argb =
    if (hex.length == RGB_HEX_LENGTH) (OPAQUE_ALPHA_MASK or parsed).toInt() else parsed.toInt()
  return TerminalColor.Rgb(argb)
}

private fun isAsciiHexDigit(ch: Char): Boolean = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
