package codes.ingram.rcli.kitty.protocol

import codes.ingram.rcli.core.surface.GraphicsLayer

internal fun KittyGraphicsEncoder.encodeFullVirtualLayers(
  layers: List<GraphicsLayer>,
): VirtualLayerBatch {
  validateFrameInputs(layers, offsetCol = 0, offsetRow = 0)
  val sb = StringBuilder()
  for (existing in activePlacements.values) {
    sb.append(deleteTrackedPlacement(existing))
  }
  activePlacements.clear()
  val resolved = ArrayList<ResolvedVirtualPlacement>(layers.size)
  for (layer in layers.sortedBy { it.zIndex }) {
    val placement = emitVirtualLayer(sb, layer)
    activePlacements[layer.id] = placement
    resolved.add(toResolvedVirtual(layer.id, placement))
  }
  evictUnpinnedEntries(sb, activePinnedIds())
  return VirtualLayerBatch(sb.toString(), resolved)
}

internal fun KittyGraphicsEncoder.encodeVirtualLayerDiff(
  layers: List<GraphicsLayer>,
): VirtualLayerBatch {
  validateFrameInputs(layers, offsetCol = 0, offsetRow = 0)
  val sorted = layers.sortedBy { it.zIndex }
  val nextById = sorted.associateBy { it.id }
  val sb = StringBuilder()
  val iter = activePlacements.entries.iterator()
  while (iter.hasNext()) {
    val (layerId, existing) = iter.next()
    val updated = nextById[layerId]
    if (updated == null || !matchesVirtualPlacement(existing, updated)) {
      iter.remove()
      sb.append(deleteTrackedPlacement(existing))
    }
  }
  val resolved = ArrayList<ResolvedVirtualPlacement>(sorted.size)
  for (layer in sorted) {
    val existing = activePlacements[layer.id]
    val current =
      if (existing != null) {
        if (!existing.ephemeral) cache[existing.cacheKey]
        existing.copy(bounds = layer.bounds, zIndex = layer.zIndex).also {
          activePlacements[layer.id] = it
        }
      } else {
        emitVirtualLayer(sb, layer).also { activePlacements[layer.id] = it }
      }
    resolved.add(toResolvedVirtual(layer.id, current))
  }
  evictUnpinnedEntries(sb, activePinnedIds())
  return VirtualLayerBatch(sb.toString(), resolved)
}

private fun KittyGraphicsEncoder.deleteTrackedPlacement(
  existing: KittyGraphicsEncoder.ActivePlacement,
): String =
  if (existing.ephemeral) encodeDeleteImage(existing.imageId, freeData = true)
  else encodeDeletePlacement(existing.imageId, existing.placementId, freeData = false)

private fun matchesVirtualPlacement(
  existing: KittyGraphicsEncoder.ActivePlacement,
  layer: GraphicsLayer,
): Boolean =
  existing.cacheKey ==
    KittyGraphicsEncoder.CacheKey(layer.contentHash, layer.pixelWidth, layer.pixelHeight) &&
    existing.bounds.width == layer.bounds.width &&
    existing.bounds.height == layer.bounds.height

private fun KittyGraphicsEncoder.emitVirtualLayer(
  sb: StringBuilder,
  layer: GraphicsLayer,
): KittyGraphicsEncoder.ActivePlacement {
  val key = KittyGraphicsEncoder.CacheKey(layer.contentHash, layer.pixelWidth, layer.pixelHeight)
  val placementId = allocatePlacementId()
  val cached = cache[key]
  if (cached != null) {
    sb.append(
      formatApc(
        "a=p,U=1,i=${cached.imageId},p=$placementId," +
          "c=${layer.bounds.width},r=${layer.bounds.height}${quietSuffix()}",
      ),
    )
    return KittyGraphicsEncoder.ActivePlacement(
      key,
      cached.imageId,
      placementId,
      layer.bounds,
      layer.zIndex,
      0,
      0,
      false,
    )
  }
  val imageId = allocateImageId()
  val header =
    "a=T,U=1,f=32,s=${layer.pixelWidth},v=${layer.pixelHeight}," +
      "i=$imageId,p=$placementId,c=${layer.bounds.width},r=${layer.bounds.height}" +
      "${compressionSuffix()}${quietSuffix()}"
  KittyGraphicsEncoder.appendChunkedApc(
    sb,
    header,
    encodePayload(layer.copyRgbaPixels()),
    tmuxPassthrough,
  )
  val byteSize = layer.pixelByteSize.toLong()
  val ephemeral = byteSize > maxCacheBytes
  if (!ephemeral) {
    cache[key] = KittyGraphicsEncoder.CacheEntry(imageId, byteSize)
    totalCachedBytes += byteSize
  }
  return KittyGraphicsEncoder.ActivePlacement(
    key,
    imageId,
    placementId,
    layer.bounds,
    layer.zIndex,
    0,
    0,
    ephemeral,
  )
}

private fun toResolvedVirtual(
  layerId: Int,
  p: KittyGraphicsEncoder.ActivePlacement,
): ResolvedVirtualPlacement =
  ResolvedVirtualPlacement(layerId, p.imageId, p.placementId, p.bounds, p.zIndex)
