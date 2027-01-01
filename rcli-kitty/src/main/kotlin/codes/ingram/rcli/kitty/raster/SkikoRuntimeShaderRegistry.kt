package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.ShaderData
import codes.ingram.rcli.core.context.DecodedBitmap
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader

private const val MAX_CACHED_EFFECTS = 64
private const val MAX_SHADER_SOURCE_LENGTH = 64 * 1024
private const val MAX_INT_UNIFORM_COMPONENTS = 4

/**
 * Compiles, caches, and binds RemoteCompose [ShaderData] (AGSL/SkSL) into Skia [Shader]s via
 * Skiko's [RuntimeEffect] and [RuntimeShaderBuilder].
 *
 * Compiled [RuntimeEffect]s are stored in a bounded LRU cache keyed by source text so animated
 * uniforms avoid recompiling each frame, and invalid sources are negative-cached to avoid repeated
 * JNI compilation errors. Calling [close] disposes all cached native effects.
 */
internal class SkikoRuntimeShaderRegistry(
  private val maxCachedEffects: Int = MAX_CACHED_EFFECTS,
) : AutoCloseable {
  init {
    require(maxCachedEffects > 0) { "maxCachedEffects must be positive, was $maxCachedEffects" }
  }

  private val effectCache: LinkedHashMap<String, RuntimeEffect?> =
    object :
      LinkedHashMap<String, RuntimeEffect?>(
        minOf(maxCachedEffects, MAX_CACHED_EFFECTS) + 1,
        0.75f,
        true,
      ) {
      override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<String, RuntimeEffect?>,
      ): Boolean {
        val evict = size > maxCachedEffects
        if (evict) eldest.value?.close()
        return evict
      }
    }

  private var closed: Boolean = false

  /** Whether [close] has been invoked on this registry. */
  val isClosed: Boolean
    get() = closed

  /** Number of source entries currently held in the cache (including negative-cached failures). */
  val cacheSize: Int
    get() = effectCache.size

  /**
   * Builds a fresh Skia [Shader] from [shaderData] and its resolved [source] text, or returns
   * `null` if the shader fails to compile, has invalid uniforms, or references a missing bitmap.
   *
   * The caller owns and must close the returned [Shader].
   */
  fun buildShader(
    shaderData: ShaderData,
    source: String,
    bitmapResolver: (Int) -> DecodedBitmap?,
  ): Shader? {
    if (closed || source.isBlank() || source.length > MAX_SHADER_SOURCE_LENGTH) return null
    val effect = getOrCompileEffect(source) ?: return null
    val childShaders = ArrayList<Shader>()
    return try {
      RuntimeShaderBuilder(effect).use { builder ->
        if (!bindFloatUniforms(builder, shaderData)) return null
        if (!bindIntUniforms(builder, shaderData)) return null
        if (!bindBitmapUniforms(builder, shaderData, bitmapResolver, childShaders)) return null
        builder.makeShader()
      }
    } catch (_: RuntimeException) {
      null
    } finally {
      for (child in childShaders) child.close()
    }
  }

  /** Idempotently disposes all cached native [RuntimeEffect] instances. */
  override fun close() {
    if (closed) return
    closed = true
    for (effect in effectCache.values) effect?.close()
    effectCache.clear()
  }

  private fun getOrCompileEffect(source: String): RuntimeEffect? {
    if (effectCache.containsKey(source)) return effectCache[source]
    val compiled =
      try {
        RuntimeEffect.makeForShader(source)
      } catch (_: RuntimeException) {
        null
      }
    effectCache[source] = compiled
    return compiled
  }
}

private fun bindFloatUniforms(builder: RuntimeShaderBuilder, shaderData: ShaderData): Boolean {
  val names = shaderData.uniformFloatNames
  for (name in names) {
    val values = shaderData.getUniformFloats(name)
    if (values.isEmpty() || values.any { !it.isFinite() }) return false
    when (values.size) {
      1 -> builder.uniform(name, values[0])
      2 -> builder.uniform(name, values[0], values[1])
      3 -> builder.uniform(name, values[0], values[1], values[2])
      4 -> builder.uniform(name, values[0], values[1], values[2], values[3])
      else -> builder.uniform(name, values)
    }
  }
  return true
}

private fun bindIntUniforms(builder: RuntimeShaderBuilder, shaderData: ShaderData): Boolean {
  val names = shaderData.uniformIntegerNames
  for (name in names) {
    val values = shaderData.getUniformInts(name)
    if (values.isEmpty() || values.size > MAX_INT_UNIFORM_COMPONENTS) return false
    when (values.size) {
      1 -> builder.uniform(name, values[0])
      2 -> builder.uniform(name, values[0], values[1])
      3 -> builder.uniform(name, values[0], values[1], values[2])
      4 -> builder.uniform(name, values[0], values[1], values[2], values[3])
    }
  }
  return true
}

private fun bindBitmapUniforms(
  builder: RuntimeShaderBuilder,
  shaderData: ShaderData,
  bitmapResolver: (Int) -> DecodedBitmap?,
  childShaders: MutableList<Shader>,
): Boolean {
  val names = shaderData.uniformBitmapNames
  for (name in names) {
    val bitmapId = shaderData.getUniformBitmapId(name)
    if (bitmapId < 0) return false
    val decoded = bitmapResolver(bitmapId) ?: return false
    val child =
      decodedBitmapToImage(decoded)?.use { image ->
        image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null)
      } ?: return false
    childShaders.add(child)
    builder.child(name, child)
  }
  return true
}
