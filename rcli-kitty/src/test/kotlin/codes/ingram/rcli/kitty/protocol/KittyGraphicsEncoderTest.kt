package codes.ingram.rcli.kitty.protocol

import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Inflater
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class KittyGraphicsEncoderTest {

  @Test
  fun constructor_invalidConfiguration_throwsIllegalArgument() {
    assertThrows<IllegalArgumentException> { KittyGraphicsEncoder(maxCacheEntries = 0) }
    assertThrows<IllegalArgumentException> { KittyGraphicsEncoder(maxCacheEntries = -1) }
    assertThrows<IllegalArgumentException> { KittyGraphicsEncoder(maxCacheBytes = 0L) }
    assertThrows<IllegalArgumentException> { KittyGraphicsEncoder(maxCacheBytes = -4L) }
    assertThrows<IllegalArgumentException> { KittyGraphicsEncoder(quietLevel = -1) }
    assertThrows<IllegalArgumentException> { KittyGraphicsEncoder(quietLevel = 3) }
  }

  @Test
  fun encodeTransmit_invalidDimensionsOrBuffer_throwsIllegalArgument() {
    val encoder = KittyGraphicsEncoder(compress = false)
    val valid2x2 = ByteArray(16)

    assertThrows<IllegalArgumentException> { encoder.encodeTransmit(valid2x2, 2, 2, imageId = 0) }
    assertThrows<IllegalArgumentException> { encoder.encodeTransmit(valid2x2, 2, 2, imageId = -5) }
    assertThrows<IllegalArgumentException> { encoder.encodeTransmit(valid2x2, 0, 2, imageId = 1) }
    assertThrows<IllegalArgumentException> { encoder.encodeTransmit(valid2x2, 2, 0, imageId = 1) }
    assertThrows<IllegalArgumentException> { encoder.encodeTransmit(ByteArray(12), 2, 2, 1) }
    assertThrows<IllegalArgumentException> { encoder.encodeTransmit(ByteArray(20), 2, 2, 1) }
    // 65536 * 65536 * 4 overflows 32-bit Int to 0; Long math must reject an empty buffer.
    assertThrows<IllegalArgumentException> {
      encoder.encodeTransmit(ByteArray(0), 65_536, 65_536, imageId = 1)
    }
  }

  @Test
  fun encodeTransmit_uncompressedSmallImage_emitsSingleChunkWithExactRgbaPayload() {
    val encoder = KittyGraphicsEncoder(compress = false, quietLevel = 2)
    val pixels = byteArrayOf(10, 20, 30, -1, 40, 50, 60, -128, 70, 80, 90, 0, 1, 2, 3, 4)

    val wire = encoder.encodeTransmit(pixels, pixelWidth = 2, pixelHeight = 2, imageId = 7)
    val chunks = parseApcChunks(wire)

    assertThat(chunks).hasSize(1)
    assertThat(chunks[0].control).isEqualTo("a=t,f=32,s=2,v=2,i=7,q=2,m=0")
    assertThat(chunks[0].control).doesNotContain("o=z")
    assertThat(Base64.getDecoder().decode(chunks[0].payload)).isEqualTo(pixels)
  }

  @Test
  fun encodeTransmit_compressedImage_emitsZlibAndRoundTripsViaInflater() {
    val encoder = KittyGraphicsEncoder(compress = true, quietLevel = 2)
    val pixels = createPatternRgba(width = 32, height = 16, seed = 42)

    val wire = encoder.encodeTransmit(pixels, pixelWidth = 32, pixelHeight = 16, imageId = 3)
    val chunks = parseApcChunks(wire)

    assertThat(chunks).isNotEmpty()
    assertThat(chunks[0].control).contains("a=t,f=32,s=32,v=16,i=3,o=z,q=2,")
    val compressedBytes = Base64.getDecoder().decode(chunks.joinToString("") { it.payload })
    // RFC 1950 zlib stream starts with CMF byte whose low nibble (compression method) is 8
    // (DEFLATE).
    assertThat(compressedBytes[0].toInt() and 0x0F).isEqualTo(8)
    assertThat(inflateZlib(compressedBytes)).isEqualTo(pixels)
  }

  @Test
  fun appendChunkedApc_boundaryPayloadLengths_splitsAt4096WithExactMoreFlags() {
    val header = "a=t,f=32,s=1,v=1,i=1,q=2"

    for (length in listOf(0, 4095, 4096, 4097, 8192, 8193)) {
      val payload = "A".repeat(length)
      val sb = StringBuilder()
      KittyGraphicsEncoder.appendChunkedApc(sb, header, payload)
      val chunks = parseApcChunks(sb.toString())

      val expectedChunks =
        when (length) {
          0,
          4095,
          4096 -> 1
          4097,
          8192 -> 2
          else -> 3
        }
      assertThat(chunks).hasSize(expectedChunks)
      assertThat(chunks.joinToString("") { it.payload }).isEqualTo(payload)

      if (expectedChunks == 1) {
        assertThat(chunks[0].control).isEqualTo("$header,m=0")
      } else {
        assertThat(chunks[0].control).isEqualTo("$header,m=1")
        assertThat(chunks[0].payload.length).isEqualTo(KittyGraphicsEncoder.MAX_CHUNK_SIZE)
        for (i in 1 until expectedChunks - 1) {
          assertThat(chunks[i].control).isEqualTo("m=1")
          assertThat(chunks[i].payload.length).isEqualTo(KittyGraphicsEncoder.MAX_CHUNK_SIZE)
        }
        assertThat(chunks.last().control).isEqualTo("m=0")
        assertThat(chunks.last().payload.length).isAtMost(KittyGraphicsEncoder.MAX_CHUNK_SIZE)
        assertThat(chunks.last().payload.length).isAtLeast(1)
      }
    }
  }

  @Test
  fun encodeTransmit_largeUncompressedRgba_chunksAt4096AndRoundTrips() {
    val encoder = KittyGraphicsEncoder(compress = false, quietLevel = 2)
    // 3072B -> 4096 b64 (1 chunk), 3076B -> 4104 b64 (2 chunks),
    // 6144B -> 8192 b64 (2 chunks), 6148B -> 8200 b64 (3 chunks).
    val cases = listOf(768 to 1, 769 to 2, 1536 to 2, 1537 to 3)

    for ((pixelWidth, expectedChunkCount) in cases) {
      val pixels = createPatternRgba(width = pixelWidth, height = 1, seed = pixelWidth)
      val wire =
        encoder.encodeTransmit(pixels, pixelWidth = pixelWidth, pixelHeight = 1, imageId = 9)
      val chunks = parseApcChunks(wire)

      assertThat(chunks).hasSize(expectedChunkCount)
      for (i in 0 until chunks.lastIndex) {
        assertThat(chunks[i].payload.length).isEqualTo(KittyGraphicsEncoder.MAX_CHUNK_SIZE)
        assertThat(chunks[i].payload.length % 4).isEqualTo(0)
      }
      val decoded = Base64.getDecoder().decode(chunks.joinToString("") { it.payload })
      assertThat(decoded).isEqualTo(pixels)
    }
  }

  @Test
  fun encodePlace_zIndexAndOffsets_emitsOneBasedCupAndCursorPreserve() {
    val encoder = KittyGraphicsEncoder(quietLevel = 2)

    val negZ =
      encoder.encodePlace(
        imageId = 4,
        placementId = 11,
        bounds = CellRect(left = 3, top = 5, right = 13, bottom = 9),
        zIndex = -10,
        offsetCol = 2,
        offsetRow = 1,
      )
    assertThat(negZ).isEqualTo("\u001b[7;6H\u001b_Ga=p,i=4,p=11,c=10,r=4,z=-10,C=1,q=2\u001b\\")

    val zeroZ =
      encoder.encodePlace(
        imageId = 4,
        placementId = 12,
        bounds = CellRect(left = 0, top = 0, right = 1, bottom = 1),
        zIndex = 0,
      )
    assertThat(zeroZ).isEqualTo("\u001b[1;1H\u001b_Ga=p,i=4,p=12,c=1,r=1,z=0,C=1,q=2\u001b\\")

    val overflowOffset =
      encoder.encodePlace(
        imageId = 1,
        placementId = 1,
        bounds = CellRect(left = 10, top = 20, right = 11, bottom = 21),
        zIndex = 5,
        offsetCol = Int.MAX_VALUE,
        offsetRow = Int.MAX_VALUE,
      )
    val expectedRow = Int.MAX_VALUE.toLong() + 21L
    val expectedCol = Int.MAX_VALUE.toLong() + 11L
    assertThat(overflowOffset).startsWith("\u001b[$expectedRow;${expectedCol}H")

    assertThrows<IllegalArgumentException> {
      encoder.encodePlace(0, 1, CellRect(0, 0, 1, 1))
    }
    assertThrows<IllegalArgumentException> {
      encoder.encodePlace(1, 0, CellRect(0, 0, 1, 1))
    }
    assertThrows<IllegalArgumentException> {
      encoder.encodePlace(1, 1, CellRect.EMPTY)
    }
    assertThrows<IllegalArgumentException> {
      encoder.encodePlace(1, 1, CellRect(0, 0, 1, 1), offsetCol = -1)
    }
    assertThrows<IllegalArgumentException> {
      encoder.encodePlace(1, 1, CellRect(0, 0, 1, 1), offsetRow = -1)
    }
  }

  @Test
  fun encodeDeleteCommands_keepVsFreeDataAndQuietLevel_emitsExactSpecSelectors() {
    val quietEncoder = KittyGraphicsEncoder(quietLevel = 2)
    assertThat(quietEncoder.encodeDeletePlacement(3, 8, freeData = false))
      .isEqualTo("\u001b_Ga=d,d=i,i=3,p=8,q=2\u001b\\")
    assertThat(quietEncoder.encodeDeletePlacement(3, 8, freeData = true))
      .isEqualTo("\u001b_Ga=d,d=I,i=3,p=8,q=2\u001b\\")
    assertThat(quietEncoder.encodeDeleteImage(3, freeData = true))
      .isEqualTo("\u001b_Ga=d,d=I,i=3,q=2\u001b\\")
    assertThat(quietEncoder.encodeDeleteImage(3, freeData = false))
      .isEqualTo("\u001b_Ga=d,d=i,i=3,q=2\u001b\\")
    assertThat(quietEncoder.encodeDeleteAll(freeData = false))
      .isEqualTo("\u001b_Ga=d,d=a,q=2\u001b\\")
    assertThat(quietEncoder.encodeDeleteAll(freeData = true))
      .isEqualTo("\u001b_Ga=d,d=A,q=2\u001b\\")

    val verboseEncoder = KittyGraphicsEncoder(quietLevel = 0)
    assertThat(verboseEncoder.encodeDeleteImage(3, freeData = true))
      .isEqualTo("\u001b_Ga=d,d=I,i=3\u001b\\")
    assertThat(verboseEncoder.encodeDeleteAll(freeData = false))
      .isEqualTo("\u001b_Ga=d,d=a\u001b\\")

    assertThrows<IllegalArgumentException> { quietEncoder.encodeDeleteImage(0) }
    assertThrows<IllegalArgumentException> { quietEncoder.encodeDeleteImage(-1) }
    assertThrows<IllegalArgumentException> { quietEncoder.encodeDeletePlacement(0, 1) }
    assertThrows<IllegalArgumentException> { quietEncoder.encodeDeletePlacement(1, 0) }
  }

  @Test
  fun encodeLayerDiff_unchangedLayers_returnsEmptyString() {
    val encoder = KittyGraphicsEncoder(compress = false)
    val layer = createLayer(id = -5, zIndex = -1, hash = 100L)

    val first = encoder.encodeLayerDiff(listOf(layer), offsetCol = 1, offsetRow = 2)
    assertThat(first).contains("a=T,")
    assertThat(first).contains("i=1,p=1,")
    assertThat(encoder.activePlacementCount).isEqualTo(1)

    val second = encoder.encodeLayerDiff(listOf(layer), offsetCol = 1, offsetRow = 2)
    assertThat(second).isEmpty()
  }

  @Test
  fun encodeLayerDiff_removedThenReaddedLayer_deletesWithLowercaseIAndReusesCache() {
    val encoder = KittyGraphicsEncoder(compress = false)
    val layer = createLayer(id = 10, zIndex = 2, hash = 200L)

    val frame1 = encoder.encodeLayerDiff(listOf(layer))
    assertThat(frame1).contains("a=T,f=32,s=2,v=2,i=1,p=1,")
    assertThat(encoder.cachedImageCount).isEqualTo(1)
    assertThat(encoder.activePlacementCount).isEqualTo(1)

    val frame2 = encoder.encodeLayerDiff(emptyList())
    assertThat(frame2).isEqualTo("\u001b_Ga=d,d=i,i=1,p=1,q=2\u001b\\")
    assertThat(encoder.cachedImageCount).isEqualTo(1)
    assertThat(encoder.activePlacementCount).isEqualTo(0)

    val frame3 = encoder.encodeLayerDiff(listOf(layer))
    assertThat(frame3).contains("a=p,i=1,p=2,")
    assertThat(frame3).doesNotContain("a=T")
    assertThat(encoder.activePlacementCount).isEqualTo(1)
  }

  @Test
  fun encodeLayerDiff_movedOrReorderedLayer_replacesPlacementWithoutRetransmit() {
    val encoder = KittyGraphicsEncoder(compress = false)
    val original = createLayer(id = 1, zIndex = -1, hash = 300L, bounds = CellRect(0, 0, 4, 2))
    val moved = createLayer(id = 1, zIndex = 3, hash = 300L, bounds = CellRect(5, 4, 9, 6))

    encoder.encodeLayerDiff(listOf(original))
    val diff = encoder.encodeLayerDiff(listOf(moved))

    assertThat(diff).contains("\u001b_Ga=d,d=i,i=1,p=1,q=2\u001b\\")
    assertThat(diff).contains("\u001b[5;6H\u001b_Ga=p,i=1,p=2,c=4,r=2,z=3,C=1,q=2\u001b\\")
    assertThat(diff).doesNotContain("a=T")
  }

  @Test
  fun encodeLayerDiff_entryCapExceeded_evictsLeastRecentlyUsedWithUppercaseI() {
    val encoder = KittyGraphicsEncoder(maxCacheEntries = 2, compress = false)
    val layerA = createLayer(id = 1, zIndex = 0, hash = 1L)
    val layerB = createLayer(id = 2, zIndex = 0, hash = 2L)
    val layerC = createLayer(id = 3, zIndex = 0, hash = 3L)

    encoder.encodeLayerDiff(listOf(layerA, layerB))
    // Keep A active (touches A -> B becomes LRU) while removing B.
    encoder.encodeLayerDiff(listOf(layerA))
    // Introduce C while removing A; B is LRU and must be evicted with d=I (freeing storage).
    val frame3 = encoder.encodeLayerDiff(listOf(layerC))

    assertThat(frame3).contains("\u001b_Ga=d,d=I,i=2,q=2\u001b\\")
    assertThat(frame3).doesNotContain("d=I,i=1")
    assertThat(encoder.cachedImageCount).isEqualTo(2)

    // A is still cached (HIT -> a=p); B was evicted (MISS -> a=T).
    val hitA = encoder.encodeLayerDiff(listOf(layerA))
    assertThat(hitA).contains("a=p,i=1,")
    assertThat(hitA).doesNotContain("a=T")

    val missB = encoder.encodeLayerDiff(listOf(layerB))
    assertThat(missB).contains("a=T,")
  }

  @Test
  fun encodeLayerDiff_byteBudgetExceeded_evictsOldestUntilWithinBudget() {
    // 2x2 RGBA = 16 bytes; 4x4 RGBA = 64 bytes. Budget = 64 bytes.
    val encoder = KittyGraphicsEncoder(maxCacheEntries = 10, maxCacheBytes = 64L, compress = false)
    val small1 = createLayer(id = 1, zIndex = 0, hash = 11L, pixelWidth = 2, pixelHeight = 2)
    val small2 = createLayer(id = 2, zIndex = 0, hash = 12L, pixelWidth = 2, pixelHeight = 2)
    val large = createLayer(id = 3, zIndex = 0, hash = 13L, pixelWidth = 4, pixelHeight = 4)

    encoder.encodeLayerDiff(listOf(small1, small2))
    assertThat(encoder.cachedByteSize).isEqualTo(32L)

    val diff = encoder.encodeLayerDiff(listOf(large))
    assertThat(diff).contains("\u001b_Ga=d,d=I,i=1,q=2\u001b\\")
    assertThat(diff).contains("\u001b_Ga=d,d=I,i=2,q=2\u001b\\")
    assertThat(encoder.cachedImageCount).isEqualTo(1)
    assertThat(encoder.cachedByteSize).isEqualTo(64L)
  }

  @Test
  fun encodeLayerDiff_activeFrameExceedsCaps_pinsActiveLayersAndEvictsOnceRemoved() {
    val encoder = KittyGraphicsEncoder(maxCacheEntries = 2, compress = false)
    val layerA = createLayer(id = 1, zIndex = 0, hash = 21L)
    val layerB = createLayer(id = 2, zIndex = 0, hash = 22L)
    val layerC = createLayer(id = 3, zIndex = 0, hash = 23L)

    val frame1 = encoder.encodeLayerDiff(listOf(layerA, layerB, layerC))
    // None of the active frame's images may be self-evicted during the same frame.
    assertThat(frame1).doesNotContain("d=I")
    assertThat(encoder.cachedImageCount).isEqualTo(3)

    // Removing C unpins it, allowing LRU eviction down to maxCacheEntries.
    val frame2 = encoder.encodeLayerDiff(listOf(layerA, layerB))
    assertThat(frame2).contains("\u001b_Ga=d,d=I,i=3,q=2\u001b\\")
    assertThat(encoder.cachedImageCount).isEqualTo(2)
  }

  @Test
  fun encodeLayerDiff_oversizeLayerExceedsMaxCacheBytes_transmitsEphemeralAndFreesOnRemoval() {
    // 4x4 RGBA = 64 bytes > maxCacheBytes (32 bytes).
    val encoder = KittyGraphicsEncoder(maxCacheEntries = 4, maxCacheBytes = 32L, compress = false)
    val oversize = createLayer(id = 1, zIndex = 0, hash = 99L, pixelWidth = 4, pixelHeight = 4)

    val frame1 = encoder.encodeLayerDiff(listOf(oversize))
    assertThat(frame1).contains("a=T,f=32,s=4,v=4,i=1,p=1,")
    assertThat(encoder.cachedImageCount).isEqualTo(0)
    assertThat(encoder.cachedByteSize).isEqualTo(0L)
    assertThat(encoder.activePlacementCount).isEqualTo(1)

    // Unchanged frame with ephemeral layer still emits zero wire bytes.
    assertThat(encoder.encodeLayerDiff(listOf(oversize))).isEmpty()

    // Removing the ephemeral layer frees terminal memory with uppercase d=I.
    val frame3 = encoder.encodeLayerDiff(emptyList())
    assertThat(frame3).isEqualTo("\u001b_Ga=d,d=I,i=1,q=2\u001b\\")
    assertThat(encoder.activePlacementCount).isEqualTo(0)
  }

  @Test
  fun encodeLayerDiff_duplicateIdsOrNegativeOffsets_throwsIllegalArgument() {
    val encoder = KittyGraphicsEncoder()
    val a = createLayer(id = 5, zIndex = 0, hash = 1L)
    val b = createLayer(id = 5, zIndex = 1, hash = 2L)

    assertThrows<IllegalArgumentException> { encoder.encodeLayerDiff(listOf(a, b)) }
    assertThrows<IllegalArgumentException> { encoder.encodeLayerDiff(listOf(a), offsetCol = -1) }
    assertThrows<IllegalArgumentException> { encoder.encodeLayerDiff(listOf(a), offsetRow = -1) }
  }

  @Test
  fun encodeLayerDiff_sameHashDifferentDimensions_missesCacheAndRetransmits() {
    val encoder = KittyGraphicsEncoder(compress = false)
    val wide = createLayer(id = 1, zIndex = 0, hash = 42L, pixelWidth = 4, pixelHeight = 1)
    val square = createLayer(id = 1, zIndex = 0, hash = 42L, pixelWidth = 2, pixelHeight = 2)

    val frame1 = encoder.encodeLayerDiff(listOf(wide))
    assertThat(frame1).contains("a=T,f=32,s=4,v=1,i=1,p=1,")

    val frame2 = encoder.encodeLayerDiff(listOf(square))
    assertThat(frame2).contains("\u001b_Ga=d,d=i,i=1,p=1,q=2\u001b\\")
    assertThat(frame2).contains("a=T,f=32,s=2,v=2,i=2,p=2,")
    assertThat(encoder.cachedImageCount).isEqualTo(2)
  }

  @Test
  fun encodeFullLayersAndReset_existingCache_reusesOnFullAndFreesOnReset() {
    val encoder = KittyGraphicsEncoder(compress = false)
    val layer = createLayer(id = 1, zIndex = 0, hash = 55L)
    val second = createLayer(id = 2, zIndex = 1, hash = 56L, pixelWidth = 2, pixelHeight = 2)

    encoder.encodeFullLayers(listOf(layer, second), clearExisting = false)
    assertThat(encoder.cachedImageCount).isEqualTo(2)

    val fullReuse = encoder.encodeFullLayers(listOf(layer), clearExisting = true)
    assertThat(fullReuse).startsWith("\u001b_Ga=d,d=a,q=2\u001b\\")
    assertThat(fullReuse).contains("a=p,i=1,")
    assertThat(fullReuse).doesNotContain("a=T")

    val resetWire = encoder.reset()
    val resetControls = parseApcChunks(resetWire).map { it.control }
    assertThat(resetControls)
      .containsExactly("a=d,d=I,i=2,q=2", "a=d,d=I,i=1,q=2", "a=d,d=A,q=2")
      .inOrder()
    assertThat(encoder.cachedImageCount).isEqualTo(0)
    assertThat(encoder.cachedByteSize).isEqualTo(0L)
    assertThat(encoder.activePlacementCount).isEqualTo(0)

    val emptyResetWire = encoder.reset()
    assertThat(emptyResetWire).isEqualTo("\u001b_Ga=d,d=A,q=2\u001b\\")

    val afterReset = encoder.encodeFullLayers(listOf(layer), clearExisting = false)
    assertThat(afterReset).contains("a=T,")
  }

  @Test
  fun reset_unplacedCachedAndVirtualImages_emitsUppercaseDeleteImageAndDeleteAll() {
    // 2x2 RGBA = 16 bytes (cached); 4x4 RGBA = 64 bytes (oversize ephemeral > 32 bytes).
    val encoder = KittyGraphicsEncoder(maxCacheEntries = 8, maxCacheBytes = 32L, compress = false)
    val unplacedCached =
      createLayer(id = 1, zIndex = 0, hash = 101L, pixelWidth = 2, pixelHeight = 2)
    val cachedVirtual =
      createLayer(id = 2, zIndex = 0, hash = 102L, pixelWidth = 2, pixelHeight = 2)
    val oversizeVirtual =
      createLayer(id = 3, zIndex = 0, hash = 103L, pixelWidth = 4, pixelHeight = 4)
    val oversizeDirect =
      createLayer(id = 4, zIndex = 0, hash = 104L, pixelWidth = 4, pixelHeight = 4)

    // 1. Transmit & place direct cached image (id=1), then remove its placement so it has 0 refs.
    encoder.encodeLayerDiff(listOf(unplacedCached))
    encoder.encodeLayerDiff(emptyList())
    // 2. Transmit cached U=1 virtual placement (id=2).
    val vpCached = encoder.encodeVirtualPlacement(cachedVirtual)
    assertThat(vpCached.imageId).isEqualTo(2)
    // 3. Transmit oversize ephemeral U=1 virtual placement (id=3).
    val vpOversize = encoder.encodeVirtualPlacement(oversizeVirtual)
    assertThat(vpOversize.imageId).isEqualTo(3)
    // 4. Transmit active oversize ephemeral direct placement (id=4).
    encoder.encodeLayerDiff(listOf(oversizeDirect))

    assertThat(encoder.cachedImageCount).isEqualTo(2)
    assertThat(encoder.cachedByteSize).isEqualTo(32L)
    assertThat(encoder.activePlacementCount).isEqualTo(1)

    val resetControls = parseApcChunks(encoder.reset()).map { it.control }
    assertThat(resetControls)
      .containsExactly(
        "a=d,d=I,i=1,q=2",
        "a=d,d=I,i=2,q=2",
        "a=d,d=I,i=4,q=2",
        "a=d,d=I,i=3,q=2",
        "a=d,d=A,q=2",
      )
      .inOrder()
    assertThat(encoder.cachedImageCount).isEqualTo(0)
    assertThat(encoder.cachedByteSize).isEqualTo(0L)
    assertThat(encoder.activePlacementCount).isEqualTo(0)

    // Negative control: a second reset emits only d=A (no stale ephemeral or cached d=I).
    assertThat(encoder.reset()).isEqualTo("\u001b_Ga=d,d=A,q=2\u001b\\")
  }

  @Test
  fun encodeVirtualPlacement_missThenHit_emitsU1WithoutCupOrCursorPreserve() {
    val encoder = KittyGraphicsEncoder(compress = false, quietLevel = 2)
    val layer = createLayer(id = 1, zIndex = 5, hash = 777L, bounds = CellRect(2, 3, 8, 6))

    val miss = encoder.encodeVirtualPlacement(layer)
    assertThat(miss.imageId).isEqualTo(1)
    assertThat(miss.placementId).isEqualTo(1)
    assertThat(miss.apcSequence).startsWith("\u001b_Ga=T,U=1,f=32,s=2,v=2,i=1,p=1,c=6,r=3,q=2,m=0;")
    assertThat(miss.apcSequence).doesNotContain("\u001b[")
    assertThat(miss.apcSequence).doesNotContain("C=1")

    val hit = encoder.encodeVirtualPlacement(layer)
    assertThat(hit.imageId).isEqualTo(1)
    assertThat(hit.placementId).isEqualTo(2)
    assertThat(hit.apcSequence).isEqualTo("\u001b_Ga=p,U=1,i=1,p=2,c=6,r=3,q=2\u001b\\")
  }

  @Test
  fun encodeVirtualPlacement_placementIdWrapsAt24BitCeiling_staysValidForUnicodePlaceholders() {
    val encoder = KittyGraphicsEncoder(compress = false, quietLevel = 2)
    val directLayer = createLayer(id = 1, zIndex = 0, hash = 801L)
    val virtualLayer = createLayer(id = 2, zIndex = 0, hash = 802L, bounds = CellRect(0, 0, 4, 2))

    // Pin placementId=1 in activePlacements so wraparound must skip it.
    encoder.encodeLayerDiff(listOf(directLayer))
    encoder.setNextIdsForTesting(nextPlacementId = KittyUnicodePlaceholders.MAX_24_BIT_ID)

    val atCeiling = encoder.encodeVirtualPlacement(virtualLayer)
    assertThat(atCeiling.placementId).isEqualTo(KittyUnicodePlaceholders.MAX_24_BIT_ID)
    val rowAtCeiling =
      KittyUnicodePlaceholders.encodeRow(
        row = 0,
        cols = virtualLayer.bounds.width,
        imageId = atCeiling.imageId,
        placementId = atCeiling.placementId,
      )
    assertThat(rowAtCeiling).contains("\u001b[58;2;255;255;255m")

    // Wrapping past 0x00FFFFFF must stay in 1..0x00FFFFFF and skip active placementId=1.
    val wrapped = encoder.encodeVirtualPlacement(virtualLayer)
    assertThat(wrapped.placementId).isEqualTo(2)
    assertThat(wrapped.placementId).isIn(1..KittyUnicodePlaceholders.MAX_24_BIT_ID)
    val rowWrapped =
      KittyUnicodePlaceholders.encodeRow(
        row = 0,
        cols = virtualLayer.bounds.width,
        imageId = wrapped.imageId,
        placementId = wrapped.placementId,
      )
    assertThat(rowWrapped).contains("\u001b[58;2;0;0;2m")

    // Negative control: once directLayer (placementId=1) is removed, wraparound reuses 1 cleanly.
    encoder.encodeLayerDiff(emptyList())
    encoder.setNextIdsForTesting(nextPlacementId = KittyUnicodePlaceholders.MAX_24_BIT_ID)
    assertThat(encoder.encodeVirtualPlacement(virtualLayer).placementId)
      .isEqualTo(KittyUnicodePlaceholders.MAX_24_BIT_ID)
    assertThat(encoder.encodeVirtualPlacement(virtualLayer).placementId).isEqualTo(1)
  }

  @Test
  fun encodeLayerDiff_imageIdWrapsPastIntMax_skipsLiveCachedAndEphemeralIds() {
    // 2x2 RGBA = 16B (fits 3x in 48B budget); 4x4 RGBA = 64B (oversize ephemeral > 48B).
    val encoder = KittyGraphicsEncoder(maxCacheEntries = 8, maxCacheBytes = 48L, compress = false)
    val cachedLayer = createLayer(id = 1, zIndex = 0, hash = 901L, pixelWidth = 2, pixelHeight = 2)
    val oversizeVirtual =
      createLayer(id = 2, zIndex = 0, hash = 902L, pixelWidth = 4, pixelHeight = 4)
    val oversizeDirect =
      createLayer(id = 3, zIndex = 0, hash = 903L, pixelWidth = 4, pixelHeight = 4)
    val layerAtMax = createLayer(id = 4, zIndex = 0, hash = 904L, pixelWidth = 2, pixelHeight = 2)
    val layerAfterWrap =
      createLayer(id = 5, zIndex = 0, hash = 905L, pixelWidth = 2, pixelHeight = 2)

    // id=1 live in cache; id=2 live in ephemeralVirtualImageIds; id=3 live in activePlacements.
    encoder.encodeLayerDiff(listOf(cachedLayer))
    assertThat(encoder.encodeVirtualPlacement(oversizeVirtual).imageId).isEqualTo(2)
    val withEphemeralDirect = encoder.encodeLayerDiff(listOf(cachedLayer, oversizeDirect))
    assertThat(withEphemeralDirect).contains("a=T,f=32,s=4,v=4,i=3,")

    encoder.setNextIdsForTesting(nextImageId = Int.MAX_VALUE)

    val frameAtMax = encoder.encodeLayerDiff(listOf(cachedLayer, oversizeDirect, layerAtMax))
    assertThat(frameAtMax).contains("a=T,f=32,s=2,v=2,i=${Int.MAX_VALUE},")

    val frameAfterWrap =
      encoder.encodeLayerDiff(listOf(cachedLayer, oversizeDirect, layerAtMax, layerAfterWrap))
    assertThat(frameAfterWrap).contains("a=T,f=32,s=2,v=2,i=4,")
    assertThat(frameAfterWrap).doesNotContain("i=1,")
    assertThat(frameAfterWrap).doesNotContain("i=2,")
    assertThat(frameAfterWrap).doesNotContain("i=3,")

    // Verify original cachedLayer (imageId=1) was never overwritten and still hits cache.
    encoder.encodeLayerDiff(listOf(oversizeDirect, layerAtMax, layerAfterWrap))
    val reuseCached =
      encoder.encodeLayerDiff(listOf(cachedLayer, oversizeDirect, layerAtMax, layerAfterWrap))
    assertThat(reuseCached).contains("a=p,i=1,")
    assertThat(reuseCached).doesNotContain("a=T")
  }

  private data class ApcChunk(val control: String, val payload: String)

  private fun parseApcChunks(wire: String): List<ApcChunk> {
    val chunks = mutableListOf<ApcChunk>()
    var cursor = 0
    while (cursor < wire.length) {
      val start = wire.indexOf("\u001b_G", cursor)
      if (start < 0) break
      val end = wire.indexOf("\u001b\\", start + 3)
      require(end > start) { "Unterminated APC G chunk in $wire" }
      val body = wire.substring(start + 3, end)
      val semi = body.indexOf(';')
      if (semi < 0) {
        chunks.add(ApcChunk(body, ""))
      } else {
        chunks.add(ApcChunk(body.substring(0, semi), body.substring(semi + 1)))
      }
      cursor = end + 2
    }
    return chunks
  }

  private fun inflateZlib(compressed: ByteArray): ByteArray {
    val inflater = Inflater()
    try {
      inflater.setInput(compressed)
      val out = ByteArrayOutputStream()
      val buffer = ByteArray(4096)
      while (!inflater.finished()) {
        val count = inflater.inflate(buffer)
        if (count > 0) {
          out.write(buffer, 0, count)
        } else if (inflater.needsInput()) {
          break
        }
      }
      return out.toByteArray()
    } finally {
      inflater.end()
    }
  }

  private fun createLayer(
    id: Int,
    zIndex: Int,
    hash: Long,
    pixelWidth: Int = 2,
    pixelHeight: Int = 2,
    bounds: CellRect = CellRect(0, 0, 2, 2),
  ): GraphicsLayer =
    GraphicsLayer(
      id = id,
      zIndex = zIndex,
      bounds = bounds,
      pixelWidth = pixelWidth,
      pixelHeight = pixelHeight,
      contentHash = hash,
      rgbaPixels = createPatternRgba(pixelWidth, pixelHeight, hash.toInt()),
    )

  private fun createPatternRgba(width: Int, height: Int, seed: Int): ByteArray {
    val bytes = ByteArray(width * height * 4)
    for (i in bytes.indices) {
      bytes[i] = ((i * 31 + seed * 17) and 0xFF).toByte()
    }
    return bytes
  }
}
