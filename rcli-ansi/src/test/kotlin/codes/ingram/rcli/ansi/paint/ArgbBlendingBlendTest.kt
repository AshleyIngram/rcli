package codes.ingram.rcli.ansi.paint

import androidx.compose.remote.core.operations.paint.PaintBundle
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class ArgbBlendingBlendTest {
  @Test
  fun blend_allPorterDuffModesOpaqueAndTranslucent_matchesPremultipliedMath() {
    val red = 0xFFFF0000.toInt()
    val blue = 0xFF0000FF.toInt()
    val halfRed = 0x80FF0000.toInt()
    val halfBlue = 0x800000FF.toInt()

    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_CLEAR)).isEqualTo(0)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_SRC)).isEqualTo(red)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_DST)).isEqualTo(blue)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_SRC_OVER)).isEqualTo(red)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_NULL)).isEqualTo(red)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_DST_OVER)).isEqualTo(blue)
    assertThat(ArgbBlending.blend(red, 0, PaintBundle.BLEND_MODE_DST_OVER)).isEqualTo(red)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_SRC_IN)).isEqualTo(red)
    assertThat(ArgbBlending.blend(red, 0, PaintBundle.BLEND_MODE_SRC_IN)).isEqualTo(0)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_DST_IN)).isEqualTo(blue)
    assertThat(ArgbBlending.blend(0, blue, PaintBundle.BLEND_MODE_DST_IN)).isEqualTo(0)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_SRC_OUT)).isEqualTo(0)
    assertThat(ArgbBlending.blend(red, 0, PaintBundle.BLEND_MODE_SRC_OUT)).isEqualTo(red)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_DST_OUT)).isEqualTo(0)
    assertThat(ArgbBlending.blend(0, blue, PaintBundle.BLEND_MODE_DST_OUT)).isEqualTo(blue)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_SRC_ATOP)).isEqualTo(red)
    assertThat(ArgbBlending.blend(red, 0, PaintBundle.BLEND_MODE_SRC_ATOP)).isEqualTo(0)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_DST_ATOP)).isEqualTo(blue)
    assertThat(ArgbBlending.blend(red, 0, PaintBundle.BLEND_MODE_DST_ATOP)).isEqualTo(red)
    assertThat(ArgbBlending.blend(red, blue, PaintBundle.BLEND_MODE_XOR)).isEqualTo(0)
    assertThat(ArgbBlending.blend(red, 0, PaintBundle.BLEND_MODE_XOR)).isEqualTo(red)

    val plusResult = ArgbBlending.blend(halfRed, halfBlue, PaintBundle.BLEND_MODE_PLUS)
    val addResult = ArgbBlending.blend(halfRed, halfBlue, PaintBundle.PORTER_MODE_ADD)
    assertThat(plusResult).isEqualTo(addResult)
    assertThat(ArgbBlending.alpha(plusResult)).isEqualTo(255)
    assertThat((plusResult ushr 16) and 0xFF).isIn(126..130)
    assertThat(plusResult and 0xFF).isIn(126..130)

    // Half-alpha SRC_OVER over half-alpha blue -> outA = 0.75 (~191), red = 2/3 (~170), blue = 1/3
    // (~85).
    val overHalf = ArgbBlending.blend(halfRed, halfBlue, PaintBundle.BLEND_MODE_SRC_OVER)
    assertThat(ArgbBlending.alpha(overHalf)).isIn(190..193)
    assertThat((overHalf ushr 16) and 0xFF).isIn(168..172)
    assertThat(overHalf and 0xFF).isIn(83..87)
  }

  @Test
  fun blend_transparentSourceWithActiveModes_clearsBackdrop() {
    val opaqueGreen = 0xFF00FF00.toInt()
    val transparentActiveModes =
      intArrayOf(
        PaintBundle.BLEND_MODE_CLEAR,
        PaintBundle.BLEND_MODE_SRC,
        PaintBundle.BLEND_MODE_SRC_IN,
        PaintBundle.BLEND_MODE_DST_IN,
        PaintBundle.BLEND_MODE_SRC_OUT,
        PaintBundle.BLEND_MODE_DST_ATOP,
      )
    for (mode in transparentActiveModes) {
      assertThat(ArgbBlending.affectsWhenSourceTransparent(mode)).isTrue()
      assertThat(ArgbBlending.blend(0, opaqueGreen, mode)).isEqualTo(0)
    }
  }

  @Test
  fun blend_transparentSourceWithInactiveModes_preservesBackdrop() {
    val opaqueGreen = 0xFF00FF00.toInt()
    val inactiveModes =
      intArrayOf(
        PaintBundle.BLEND_MODE_DST,
        PaintBundle.BLEND_MODE_SRC_OVER,
        PaintBundle.BLEND_MODE_NULL,
        PaintBundle.BLEND_MODE_DST_OVER,
        PaintBundle.BLEND_MODE_DST_OUT,
        PaintBundle.BLEND_MODE_SRC_ATOP,
        PaintBundle.BLEND_MODE_XOR,
        PaintBundle.BLEND_MODE_PLUS,
      )
    for (mode in inactiveModes) {
      assertThat(ArgbBlending.affectsWhenSourceTransparent(mode)).isFalse()
      assertThat(ArgbBlending.blend(0, opaqueGreen, mode)).isEqualTo(opaqueGreen)
    }
  }

  @Test
  fun blend_unknownAndSeparableModes_fallsBackToSrcOver() {
    val halfRed = 0x80FF0000.toInt()
    val blue = 0xFF0000FF.toInt()
    val expected = ArgbBlending.blend(halfRed, blue, PaintBundle.BLEND_MODE_SRC_OVER)
    assertThat(ArgbBlending.blend(halfRed, blue, PaintBundle.BLEND_MODE_MULTIPLY))
      .isEqualTo(expected)
    assertThat(ArgbBlending.blend(halfRed, blue, 999)).isEqualTo(expected)
  }
}
