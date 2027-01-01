package codes.ingram.rcli.kitty.protocol

import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater

/**
 * Result of [KittyGraphicsEncoder.encodeVirtualPlacement] for `U=1` Unicode placeholder rendering.
 *
 * @property imageId Positive Kitty image ID allocated or reused from the LRU cache.
 * @property placementId Positive 24-bit Kitty placement ID (`1..0x00FFFFFF`) bound to the `U=1`
 *   virtual placement.
 * @property apcSequence Wire APC G sequence creating (and, on cache miss, transmitting) the virtual
 *   placement.
 */
data class VirtualPlacement(
  val imageId: Int,
  val placementId: Int,
  val apcSequence: String,
)

internal data class ResolvedVirtualPlacement(
  val layerId: Int,
  val imageId: Int,
  val placementId: Int,
  val bounds: CellRect,
  val zIndex: Int,
)

internal data class VirtualLayerBatch(
  val apcSequence: String,
  val placements: List<ResolvedVirtualPlacement>,
)

/**
 * Stateful Kitty Graphics Protocol (`APC G`) encoder supporting RFC 1950 zlib compression (`o=z`),
 * 4096-byte Base64 chunking, quiet mode (`q=2`), content-addressed LRU caching, z-indexed direct
 * placements (`C=1`), virtual placements (`U=1`), and incremental layer diffing.
 */
class KittyGraphicsEncoder(
  val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
  val maxCacheBytes: Long = DEFAULT_MAX_CACHE_BYTES,
  val compress: Boolean = true,
  val quietLevel: Int = DEFAULT_QUIET_LEVEL,
  val tmuxPassthrough: Boolean = false,
) {
  internal data class CacheKey(val contentHash: Long, val pixelWidth: Int, val pixelHeight: Int)

  internal data class CacheEntry(val imageId: Int, val byteSize: Long)

  internal data class ActivePlacement(
    val cacheKey: CacheKey,
    val imageId: Int,
    val placementId: Int,
    val bounds: CellRect,
    val zIndex: Int,
    val offsetCol: Int,
    val offsetRow: Int,
    val ephemeral: Boolean,
  )

  internal val cache = LinkedHashMap<CacheKey, CacheEntry>(16, 0.75f, true)
  internal val activePlacements = LinkedHashMap<Int, ActivePlacement>()
  private val ephemeralVirtualImageIds = LinkedHashSet<Int>()
  internal var totalCachedBytes: Long = 0L
  private var nextImageId: Int = 1
  private var nextPlacementId: Int = 1

  init {
    require(maxCacheEntries >= 1) { "maxCacheEntries must be >= 1, was $maxCacheEntries" }
    require(maxCacheBytes >= 1L) { "maxCacheBytes must be >= 1, was $maxCacheBytes" }
    require(quietLevel in 0..2) { "quietLevel must be in 0..2, was $quietLevel" }
  }

  /** Number of images currently retained in the content-addressed LRU cache. */
  val cachedImageCount: Int
    get() = cache.size

  /** Total uncompressed RGBA bytes currently accounted for in the LRU cache. */
  val cachedByteSize: Long
    get() = totalCachedBytes

  /** Number of active on-screen placements currently tracked by this encoder. */
  val activePlacementCount: Int
    get() = activePlacements.size

  /**
   * Emits a full graphics frame for [layers] (sorted ascending by `zIndex`).
   *
   * When [clearExisting] is `true`, emits `a=d,d=a` to clear visible non-virtual placements while
   * retaining cached terminal image data for reuse; any previously active uncached ephemeral images
   * are freed via `a=d,d=I`. When [clearExisting] is `false`, callers are expected to have already
   * cleared the screen (previously tracked direct placements are dropped without emitting `d=a`,
   * while active uncached ephemeral images are still freed via `a=d,d=I`).
   */
  fun encodeFullLayers(
    layers: List<GraphicsLayer>,
    offsetCol: Int = 0,
    offsetRow: Int = 0,
    clearExisting: Boolean = true,
  ): String =
    encodeFullLayers(layers, offsetCol, offsetRow, clearExisting) { sb, row, col ->
      appendCup(sb, row, col, offsetCol, offsetRow)
    }

  internal fun encodeFullLayers(
    layers: List<GraphicsLayer>,
    offsetCol: Int = 0,
    offsetRow: Int = 0,
    clearExisting: Boolean = true,
    appendPosition: (StringBuilder, Int, Int) -> Unit,
  ): String {
    validateFrameInputs(layers, offsetCol, offsetRow)
    val sb = StringBuilder()
    if (clearExisting) {
      sb.append(encodeDeleteAll(freeData = false))
    }
    for (existing in activePlacements.values) {
      if (existing.ephemeral) {
        sb.append(encodeDeleteImage(existing.imageId, freeData = true))
      }
    }
    activePlacements.clear()
    for (layer in layers.sortedBy { it.zIndex }) {
      val placement = emitDirectLayer(sb, layer, offsetCol, offsetRow, appendPosition)
      activePlacements[layer.id] = placement
    }
    evictUnpinnedEntries(sb, activePinnedIds())
    return sb.toString()
  }

  /**
   * Emits the minimal Kitty Graphics Protocol delta transforming tracked placements into [layers].
   *
   * Returns `""` when [layers] and offsets are identical to the currently tracked placements.
   */
  fun encodeLayerDiff(
    layers: List<GraphicsLayer>,
    offsetCol: Int = 0,
    offsetRow: Int = 0,
  ): String =
    encodeLayerDiff(layers, offsetCol, offsetRow) { sb, row, col ->
      appendCup(sb, row, col, offsetCol, offsetRow)
    }

  internal fun encodeLayerDiff(
    layers: List<GraphicsLayer>,
    offsetCol: Int = 0,
    offsetRow: Int = 0,
    appendPosition: (StringBuilder, Int, Int) -> Unit,
  ): String {
    validateFrameInputs(layers, offsetCol, offsetRow)
    val sortedLayers = layers.sortedBy { it.zIndex }
    val nextById = HashMap<Int, GraphicsLayer>(sortedLayers.size)
    for (layer in sortedLayers) {
      nextById[layer.id] = layer
    }

    val sb = StringBuilder()
    val iterator = activePlacements.entries.iterator()
    while (iterator.hasNext()) {
      val (layerId, existing) = iterator.next()
      val updated = nextById[layerId]
      if (updated == null || !matchesPlacement(existing, updated, offsetCol, offsetRow)) {
        iterator.remove()
        if (existing.ephemeral) {
          sb.append(encodeDeleteImage(existing.imageId, freeData = true))
        } else {
          sb.append(encodeDeletePlacement(existing.imageId, existing.placementId, freeData = false))
        }
      }
    }

    for (layer in sortedLayers) {
      val existing = activePlacements[layer.id]
      if (existing != null) {
        if (!existing.ephemeral) {
          cache[existing.cacheKey]
        }
      } else {
        activePlacements[layer.id] =
          emitDirectLayer(sb, layer, offsetCol, offsetRow, appendPosition)
      }
    }

    evictUnpinnedEntries(sb, activePinnedIds())
    return sb.toString()
  }

  /**
   * Transmits or reuses a cached image for [layer] and creates a `U=1` virtual placement (without
   * cursor positioning or `C=1`) for rendering via [KittyUnicodePlaceholders].
   */
  fun encodeVirtualPlacement(layer: GraphicsLayer): VirtualPlacement {
    val sb = StringBuilder()
    val key = CacheKey(layer.contentHash, layer.pixelWidth, layer.pixelHeight)
    val placementId = allocatePlacementId()
    val cached = cache[key]
    val imageId: Int
    if (cached != null) {
      imageId = cached.imageId
      sb.append(
        formatApc(
          "a=p,U=1,i=$imageId,p=$placementId," +
            "c=${layer.bounds.width},r=${layer.bounds.height}${quietSuffix()}",
        ),
      )
    } else {
      imageId = allocateImageId()
      val header =
        "a=T,U=1,f=32,s=${layer.pixelWidth},v=${layer.pixelHeight}," +
          "i=$imageId,p=$placementId,c=${layer.bounds.width},r=${layer.bounds.height}" +
          "${compressionSuffix()}${quietSuffix()}"
      appendChunkedApc(sb, header, encodePayload(layer.copyRgbaPixels()), tmuxPassthrough)
      val byteSize = layer.pixelByteSize.toLong()
      if (byteSize <= maxCacheBytes) {
        cache[key] = CacheEntry(imageId, byteSize)
        totalCachedBytes += byteSize
        val pinned = activePinnedIds().apply { add(imageId) }
        evictUnpinnedEntries(sb, pinned)
      } else {
        ephemeralVirtualImageIds.add(imageId)
      }
    }
    return VirtualPlacement(
      imageId = imageId,
      placementId = placementId,
      apcSequence = sb.toString(),
    )
  }

  /**
   * Clears all tracked placements, ephemeral virtual image IDs, and LRU cache entries, returning
   * `a=d,d=I,i=<id>` for every tracked image (freeing unreferenced cached images and `U=1` virtual
   * placements) followed by `a=d,d=A` to clear any remaining visible non-virtual placements.
   */
  fun reset(): String {
    val trackedImageIds = LinkedHashSet<Int>()
    for (entry in cache.values) {
      trackedImageIds.add(entry.imageId)
    }
    for (placement in activePlacements.values) {
      trackedImageIds.add(placement.imageId)
    }
    trackedImageIds.addAll(ephemeralVirtualImageIds)

    val sb = StringBuilder()
    for (imageId in trackedImageIds) {
      sb.append(encodeDeleteImage(imageId, freeData = true))
    }
    sb.append(encodeDeleteAll(freeData = true))

    cache.clear()
    totalCachedBytes = 0L
    activePlacements.clear()
    ephemeralVirtualImageIds.clear()
    return sb.toString()
  }

  /** Encodes a standalone `a=t` image transmission for raw RGBA8888 [rgbaPixels]. */
  fun encodeTransmit(
    rgbaPixels: ByteArray,
    pixelWidth: Int,
    pixelHeight: Int,
    imageId: Int,
  ): String {
    require(imageId > 0) { "imageId must be > 0, was $imageId" }
    require(pixelWidth > 0) { "pixelWidth must be > 0, was $pixelWidth" }
    require(pixelHeight > 0) { "pixelHeight must be > 0, was $pixelHeight" }
    val expectedBytes = pixelWidth.toLong() * pixelHeight.toLong() * 4L
    require(rgbaPixels.size.toLong() == expectedBytes) {
      "rgbaPixels size (${rgbaPixels.size}) must equal $expectedBytes " +
        "(${pixelWidth}x${pixelHeight}x4)"
    }
    val header =
      "a=t,f=32,s=$pixelWidth,v=$pixelHeight,i=$imageId${compressionSuffix()}${quietSuffix()}"
    val sb = StringBuilder()
    appendChunkedApc(sb, header, encodePayload(rgbaPixels), tmuxPassthrough)
    return sb.toString()
  }

  /** Encodes a 1-based `CUP` cursor move followed by a cursor-preserving `a=p` placement. */
  fun encodePlace(
    imageId: Int,
    placementId: Int,
    bounds: CellRect,
    zIndex: Int = 0,
    offsetCol: Int = 0,
    offsetRow: Int = 0,
  ): String {
    require(imageId > 0) { "imageId must be > 0, was $imageId" }
    require(placementId > 0) { "placementId must be > 0, was $placementId" }
    require(!bounds.isEmpty) { "bounds must not be empty: $bounds" }
    require(bounds.left >= 0 && bounds.top >= 0) { "bounds origin must be >= 0: $bounds" }
    require(offsetCol >= 0) { "offsetCol must be >= 0, was $offsetCol" }
    require(offsetRow >= 0) { "offsetRow must be >= 0, was $offsetRow" }
    val sb = StringBuilder()
    appendCup(sb, bounds.top, bounds.left, offsetCol, offsetRow)
    sb.append(
      formatApc(
        "a=p,i=$imageId,p=$placementId," +
          "c=${bounds.width},r=${bounds.height},z=$zIndex,C=1${quietSuffix()}",
      ),
    )
    return sb.toString()
  }

  /**
   * Encodes deletion of a single placement by [imageId] and [placementId] (`d=i` keeps cached image
   * data; `d=I` frees it when [freeData] is `true`).
   */
  fun encodeDeletePlacement(imageId: Int, placementId: Int, freeData: Boolean = false): String {
    require(imageId > 0) { "imageId must be > 0, was $imageId" }
    require(placementId > 0) { "placementId must be > 0, was $placementId" }
    val selector = if (freeData) 'I' else 'i'
    return formatApc("a=d,d=$selector,i=$imageId,p=$placementId${quietSuffix()}")
  }

  /**
   * Encodes deletion of an image by [imageId] (`d=I` frees stored terminal memory when [freeData]
   * is `true`; `d=i` removes only visible placements).
   */
  fun encodeDeleteImage(imageId: Int, freeData: Boolean = true): String {
    require(imageId > 0) { "imageId must be > 0, was $imageId" }
    val selector = if (freeData) 'I' else 'i'
    return formatApc("a=d,d=$selector,i=$imageId${quietSuffix()}")
  }

  /**
   * Encodes deletion of all visible non-virtual placements (`d=a` keeps cached image data; `d=A`
   * frees stored image data for those matched placements when [freeData] is `true`, without freeing
   * unreferenced 0-ref cached images or `U=1` virtual placements — use [encodeDeleteImage] with
   * `d=I,i=<id>` to free those).
   */
  fun encodeDeleteAll(freeData: Boolean = false): String {
    val selector = if (freeData) 'A' else 'a'
    return formatApc("a=d,d=$selector${quietSuffix()}")
  }

  private fun emitDirectLayer(
    sb: StringBuilder,
    layer: GraphicsLayer,
    offsetCol: Int,
    offsetRow: Int,
    appendPosition: (StringBuilder, Int, Int) -> Unit,
  ): ActivePlacement {
    val key = CacheKey(layer.contentHash, layer.pixelWidth, layer.pixelHeight)
    val placementId = allocatePlacementId()
    val cached = cache[key]
    if (cached != null) {
      appendPosition(sb, layer.bounds.top, layer.bounds.left)
      sb.append(
        formatApc(
          "a=p,i=${cached.imageId},p=$placementId," +
            "c=${layer.bounds.width},r=${layer.bounds.height}," +
            "z=${layer.zIndex},C=1${quietSuffix()}",
        ),
      )
      return ActivePlacement(
        cacheKey = key,
        imageId = cached.imageId,
        placementId = placementId,
        bounds = layer.bounds,
        zIndex = layer.zIndex,
        offsetCol = offsetCol,
        offsetRow = offsetRow,
        ephemeral = false,
      )
    }

    val imageId = allocateImageId()
    appendPosition(sb, layer.bounds.top, layer.bounds.left)
    val header =
      "a=T,f=32,s=${layer.pixelWidth},v=${layer.pixelHeight}," +
        "i=$imageId,p=$placementId,c=${layer.bounds.width},r=${layer.bounds.height}," +
        "z=${layer.zIndex},C=1${compressionSuffix()}${quietSuffix()}"
    appendChunkedApc(sb, header, encodePayload(layer.copyRgbaPixels()), tmuxPassthrough)

    val byteSize = layer.pixelByteSize.toLong()
    val ephemeral = byteSize > maxCacheBytes
    if (!ephemeral) {
      cache[key] = CacheEntry(imageId, byteSize)
      totalCachedBytes += byteSize
    }
    return ActivePlacement(
      cacheKey = key,
      imageId = imageId,
      placementId = placementId,
      bounds = layer.bounds,
      zIndex = layer.zIndex,
      offsetCol = offsetCol,
      offsetRow = offsetRow,
      ephemeral = ephemeral,
    )
  }

  internal fun evictUnpinnedEntries(sb: StringBuilder, pinnedImageIds: Set<Int>) {
    if (cache.size <= maxCacheEntries && totalCachedBytes <= maxCacheBytes) {
      return
    }
    val iterator = cache.entries.iterator()
    while (
      iterator.hasNext() && (cache.size > maxCacheEntries || totalCachedBytes > maxCacheBytes)
    ) {
      val entry = iterator.next().value
      if (entry.imageId !in pinnedImageIds) {
        iterator.remove()
        totalCachedBytes -= entry.byteSize
        sb.append(encodeDeleteImage(entry.imageId, freeData = true))
      }
    }
  }

  internal fun activePinnedIds(): MutableSet<Int> {
    val pinned = HashSet<Int>(activePlacements.size)
    for (placement in activePlacements.values) {
      if (!placement.ephemeral) {
        pinned.add(placement.imageId)
      }
    }
    return pinned
  }

  internal fun validateFrameInputs(layers: List<GraphicsLayer>, offsetCol: Int, offsetRow: Int) {
    require(offsetCol >= 0) { "offsetCol must be >= 0, was $offsetCol" }
    require(offsetRow >= 0) { "offsetRow must be >= 0, was $offsetRow" }
    val seenIds = HashSet<Int>(layers.size)
    for (layer in layers) {
      require(seenIds.add(layer.id)) { "Duplicate GraphicsLayer.id in frame: ${layer.id}" }
    }
  }

  private fun matchesPlacement(
    existing: ActivePlacement,
    layer: GraphicsLayer,
    offsetCol: Int,
    offsetRow: Int,
  ): Boolean {
    val key = CacheKey(layer.contentHash, layer.pixelWidth, layer.pixelHeight)
    return existing.cacheKey == key &&
      existing.bounds == layer.bounds &&
      existing.zIndex == layer.zIndex &&
      existing.offsetCol == offsetCol &&
      existing.offsetRow == offsetRow
  }

  internal fun encodePayload(rgbaPixels: ByteArray): String {
    val wireBytes = if (compress) compressZlib(rgbaPixels) else rgbaPixels
    return Base64.getEncoder().encodeToString(wireBytes)
  }

  internal fun compressionSuffix(): String = if (compress) ",o=z" else ""

  internal fun formatApc(body: String): String {
    val raw = "$APC_PREFIX$body$ST"
    return if (tmuxPassthrough) TmuxPassthrough.wrap(raw) else raw
  }

  internal fun quietSuffix(): String = if (quietLevel > 0) ",q=$quietLevel" else ""

  internal fun setNextIdsForTesting(
    nextImageId: Int = this.nextImageId,
    nextPlacementId: Int = this.nextPlacementId,
  ) {
    require(nextImageId >= 1) { "nextImageId must be >= 1, was $nextImageId" }
    require(nextPlacementId in 1..KittyUnicodePlaceholders.MAX_24_BIT_ID) {
      "nextPlacementId must be in 1..${KittyUnicodePlaceholders.MAX_24_BIT_ID}, " +
        "was $nextPlacementId"
    }
    this.nextImageId = nextImageId
    this.nextPlacementId = nextPlacementId
  }

  internal fun allocateImageId(): Int {
    val liveCount =
      cache.size.toLong() + activePlacements.size.toLong() + ephemeralVirtualImageIds.size.toLong()
    val maxAttempts = minOf(liveCount + 1L, Int.MAX_VALUE.toLong()).toInt()
    repeat(maxAttempts) {
      val candidate = nextImageId
      nextImageId = if (candidate == Int.MAX_VALUE) 1 else candidate + 1
      if (!isImageIdInUse(candidate)) {
        return candidate
      }
    }
    error("No available Kitty image IDs")
  }

  private fun isImageIdInUse(imageId: Int): Boolean =
    imageId in ephemeralVirtualImageIds ||
      cache.values.any { it.imageId == imageId } ||
      activePlacements.values.any { it.imageId == imageId }

  internal fun allocatePlacementId(): Int {
    val maxId = KittyUnicodePlaceholders.MAX_24_BIT_ID
    val maxAttempts = minOf(activePlacements.size + 1, maxId)
    repeat(maxAttempts) {
      val candidate = nextPlacementId
      nextPlacementId = if (candidate >= maxId) 1 else candidate + 1
      if (activePlacements.values.none { it.placementId == candidate }) {
        return candidate
      }
    }
    error("No available 24-bit Kitty placement IDs (activePlacements=${activePlacements.size})")
  }

  companion object {
    const val DEFAULT_MAX_CACHE_ENTRIES: Int = 256
    const val DEFAULT_MAX_CACHE_BYTES: Long = 64L * 1024L * 1024L
    const val DEFAULT_QUIET_LEVEL: Int = 2
    const val MAX_CHUNK_SIZE: Int = 4096

    private const val APC_PREFIX: String = "\u001b_G"
    private const val CSI: String = "\u001b["
    private const val ST: String = "\u001b\\"
    private const val DEFLATE_BUFFER_SIZE: Int = 4096

    internal fun appendChunkedApc(
      sb: StringBuilder,
      header: String,
      payload: String,
      tmuxPassthrough: Boolean = false,
    ) {
      if (payload.isEmpty()) {
        appendSingleApc(sb, "$header,m=0", tmuxPassthrough)
        return
      }
      if (payload.length <= MAX_CHUNK_SIZE) {
        appendSingleApc(sb, "$header,m=0;$payload", tmuxPassthrough)
        return
      }
      var offset = 0
      while (offset < payload.length) {
        val end = minOf(offset + MAX_CHUNK_SIZE, payload.length)
        val moreFlag = if (end == payload.length) 0 else 1
        val prefix = if (offset == 0) "$header,m=$moreFlag;" else "m=$moreFlag;"
        appendSingleApc(sb, prefix + payload.substring(offset, end), tmuxPassthrough)
        offset = end
      }
    }

    private fun appendSingleApc(sb: StringBuilder, body: String, tmuxPassthrough: Boolean) {
      val raw = "$APC_PREFIX$body$ST"
      sb.append(if (tmuxPassthrough) TmuxPassthrough.wrap(raw) else raw)
    }

    private fun appendCup(
      sb: StringBuilder,
      row: Int,
      col: Int,
      offsetCol: Int,
      offsetRow: Int,
    ) {
      val row1 = offsetRow.toLong() + row.toLong() + 1L
      val col1 = offsetCol.toLong() + col.toLong() + 1L
      sb.append(CSI).append(row1).append(';').append(col1).append('H')
    }

    private fun compressZlib(input: ByteArray): ByteArray {
      val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, false)
      try {
        deflater.setInput(input)
        deflater.finish()
        val output = ByteArrayOutputStream(minOf(input.size, DEFLATE_BUFFER_SIZE))
        val buffer = ByteArray(DEFLATE_BUFFER_SIZE)
        while (!deflater.finished()) {
          val written = deflater.deflate(buffer)
          if (written > 0) {
            output.write(buffer, 0, written)
          } else if (deflater.needsInput()) {
            break
          }
        }
        return output.toByteArray()
      } finally {
        deflater.end()
      }
    }
  }
}
