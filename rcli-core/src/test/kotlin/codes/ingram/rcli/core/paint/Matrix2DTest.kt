package codes.ingram.rcli.core.paint

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class Matrix2DTest {
  @Test
  fun matrix2D_nonFiniteEntries_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { Matrix2D(Float.NaN, 0f, 0f, 0f, 1f, 0f) }
    assertFailsWith<IllegalArgumentException> {
      Matrix2D(1f, Float.POSITIVE_INFINITY, 0f, 0f, 1f, 0f)
    }
    assertFailsWith<IllegalArgumentException> {
      Matrix2D(1f, 0f, Float.NEGATIVE_INFINITY, 0f, 1f, 0f)
    }
    assertFailsWith<IllegalArgumentException> { Matrix2D(1f, 0f, 0f, Float.NaN, 1f, 0f) }
    assertFailsWith<IllegalArgumentException> {
      Matrix2D(1f, 0f, 0f, 0f, Float.POSITIVE_INFINITY, 0f)
    }
    assertFailsWith<IllegalArgumentException> { Matrix2D(1f, 0f, 0f, 0f, 1f, Float.NaN) }

    assertFailsWith<IllegalArgumentException> { Matrix2D.IDENTITY.translate(Float.NaN, 0f) }
    assertFailsWith<IllegalArgumentException> {
      Matrix2D.IDENTITY.translate(0f, Float.POSITIVE_INFINITY)
    }
    assertFailsWith<IllegalArgumentException> { Matrix2D.IDENTITY.scale(Float.NaN, 1f) }
    assertFailsWith<IllegalArgumentException> {
      Matrix2D.IDENTITY.scale(1f, 1f, pivotX = Float.NEGATIVE_INFINITY)
    }
    assertFailsWith<IllegalArgumentException> { Matrix2D.IDENTITY.rotate(Float.NaN) }
    assertFailsWith<IllegalArgumentException> {
      Matrix2D.IDENTITY.rotate(45f, pivotY = Float.POSITIVE_INFINITY)
    }
    assertFailsWith<IllegalArgumentException> { Matrix2D.IDENTITY.skew(Float.NaN, 0f) }
    assertFailsWith<IllegalArgumentException> {
      Matrix2D.IDENTITY.skew(0f, Float.NEGATIVE_INFINITY)
    }

    // Float overflow during concat produces non-finite entries and must fail fast.
    val huge = Matrix2D.IDENTITY.scale(1e30f, 1f)
    assertFailsWith<IllegalArgumentException> { huge.concat(huge) }
  }

  @Test
  fun translateAndScale_chainedPostConcat_mapsPointInLocalOrder() {
    assertThat(Matrix2D.IDENTITY.mapX(3f, -4f)).isEqualTo(3f)
    assertThat(Matrix2D.IDENTITY.mapY(3f, -4f)).isEqualTo(-4f)

    // translate(10, 0).scale(2, 2) => local point (1, 0) scales to (2, 0), then translates to (12,
    // 0).
    val translateThenScale = Matrix2D.IDENTITY.translate(10f, 0f).scale(2f, 2f)
    assertThat(translateThenScale.mapX(1f, 0f)).isWithin(1e-5f).of(12f)
    assertThat(translateThenScale.mapY(1f, 0f)).isWithin(1e-5f).of(0f)

    // Negative control: reversing order changes result to (1 + 10) * 2 = 22.
    val scaleThenTranslate = Matrix2D.IDENTITY.scale(2f, 2f).translate(10f, 0f)
    assertThat(scaleThenTranslate.mapX(1f, 0f)).isWithin(1e-5f).of(22f)
    assertThat(scaleThenTranslate.mapY(1f, 0f)).isWithin(1e-5f).of(0f)
  }

  @Test
  fun scale_nonZeroPivot_preservesPivotPoint() {
    val pivoted = Matrix2D.IDENTITY.scale(sx = 2f, sy = 3f, pivotX = 10f, pivotY = 20f)
    assertThat(pivoted.mapX(10f, 20f)).isWithin(1e-5f).of(10f)
    assertThat(pivoted.mapY(10f, 20f)).isWithin(1e-5f).of(20f)
    assertThat(pivoted.mapX(11f, 21f)).isWithin(1e-5f).of(12f)
    assertThat(pivoted.mapY(11f, 21f)).isWithin(1e-5f).of(23f)

    // Negative control: unpivoted scale moves (10, 20) to (20, 60).
    val unpivoted = Matrix2D.IDENTITY.scale(sx = 2f, sy = 3f)
    assertThat(unpivoted.mapX(10f, 20f)).isWithin(1e-5f).of(20f)
    assertThat(unpivoted.mapY(10f, 20f)).isWithin(1e-5f).of(60f)
  }

  @Test
  fun rotate_cardinalAnglesAndPivot_rotatesClockwiseAroundPivot() {
    // Negative-zero normalization: rotating by 0 degrees produces exact IDENTITY.
    assertThat(Matrix2D.IDENTITY.rotate(0f)).isEqualTo(Matrix2D.IDENTITY)
    assertThat(Matrix2D.IDENTITY.translate(-0.0f, -0.0f)).isEqualTo(Matrix2D.IDENTITY)

    val rot90 = Matrix2D.IDENTITY.rotate(90f)
    assertThat(rot90.mapX(1f, 0f)).isWithin(1e-5f).of(0f)
    assertThat(rot90.mapY(1f, 0f)).isWithin(1e-5f).of(1f)
    assertThat(rot90.mapX(0f, 1f)).isWithin(1e-5f).of(-1f)
    assertThat(rot90.mapY(0f, 1f)).isWithin(1e-5f).of(0f)

    val rotPivoted = Matrix2D.IDENTITY.rotate(90f, pivotX = 5f, pivotY = 10f)
    assertThat(rotPivoted.mapX(5f, 10f)).isWithin(1e-5f).of(5f)
    assertThat(rotPivoted.mapY(5f, 10f)).isWithin(1e-5f).of(10f)
    assertThat(rotPivoted.mapX(8f, 10f)).isWithin(1e-5f).of(5f)
    assertThat(rotPivoted.mapY(8f, 10f)).isWithin(1e-5f).of(13f)

    val rot270 = Matrix2D.IDENTITY.rotate(270f)
    assertThat(rot270.mapX(1f, 0f)).isWithin(1e-5f).of(0f)
    assertThat(rot270.mapY(1f, 0f)).isWithin(1e-5f).of(-1f)
  }

  @Test
  fun skew_xAndYShear_mapsPointsWithShearedOffsets() {
    val skewed = Matrix2D.IDENTITY.skew(kx = 0.5f, ky = -0.25f)
    assertThat(skewed.mapX(0f, 0f)).isWithin(1e-5f).of(0f)
    assertThat(skewed.mapY(0f, 0f)).isWithin(1e-5f).of(0f)
    assertThat(skewed.mapX(4f, 8f)).isWithin(1e-5f).of(8f)
    assertThat(skewed.mapY(4f, 8f)).isWithin(1e-5f).of(7f)
  }

  @Test
  fun axisAlignedFlags_translationScaleRotationAndSkew_distinguishesTransformKinds() {
    val translated = Matrix2D.IDENTITY.translate(15f, -8f)
    assertThat(Matrix2D.IDENTITY.isAxisAlignedTranslation).isTrue()
    assertThat(Matrix2D.IDENTITY.isAxisAlignedScaleAndTranslate).isTrue()
    assertThat(translated.isAxisAlignedTranslation).isTrue()
    assertThat(translated.isAxisAlignedScaleAndTranslate).isTrue()

    val fullTurn = Matrix2D.IDENTITY.rotate(360f)
    assertThat(fullTurn.isAxisAlignedTranslation).isTrue()
    assertThat(fullTurn.isAxisAlignedScaleAndTranslate).isTrue()

    // Scale and 180-degree flip: axis-aligned scale+translate, NOT pure translation.
    val scaled = Matrix2D.IDENTITY.translate(4f, 2f).scale(2f, 0.5f)
    assertThat(scaled.isAxisAlignedTranslation).isFalse()
    assertThat(scaled.isAxisAlignedScaleAndTranslate).isTrue()

    val flipped = Matrix2D.IDENTITY.rotate(180f)
    assertThat(flipped.isAxisAlignedTranslation).isFalse()
    assertThat(flipped.isAxisAlignedScaleAndTranslate).isTrue()

    // Negative controls: non-trivial rotation and skew clear both flags.
    val rot45 = Matrix2D.IDENTITY.rotate(45f)
    assertThat(rot45.isAxisAlignedTranslation).isFalse()
    assertThat(rot45.isAxisAlignedScaleAndTranslate).isFalse()

    val rot90 = Matrix2D.IDENTITY.rotate(90f)
    assertThat(rot90.isAxisAlignedTranslation).isFalse()
    assertThat(rot90.isAxisAlignedScaleAndTranslate).isFalse()

    val skewX = Matrix2D.IDENTITY.skew(0.1f, 0f)
    assertThat(skewX.isAxisAlignedTranslation).isFalse()
    assertThat(skewX.isAxisAlignedScaleAndTranslate).isFalse()

    val skewY = Matrix2D.IDENTITY.skew(0f, -0.1f)
    assertThat(skewY.isAxisAlignedTranslation).isFalse()
    assertThat(skewY.isAxisAlignedScaleAndTranslate).isFalse()
  }

  @Test
  fun matrixStack_nestedSaveRestoreAndReset_isolatesSnapshotsAndGuardsUnderflow() {
    val stack = MatrixStack()
    assertThat(stack.depth).isEqualTo(0)
    assertThat(stack.current).isEqualTo(Matrix2D.IDENTITY)
    assertFailsWith<IllegalStateException> { stack.restore() }

    stack.translate(10f, 5f)
    val level0 = stack.current
    stack.save()
    assertThat(stack.depth).isEqualTo(1)

    stack.scale(2f, 2f)
    val level1 = stack.current
    stack.save()
    assertThat(stack.depth).isEqualTo(2)

    stack.rotate(90f)
    stack.skew(0.5f, 0f)
    assertThat(stack.current).isNotEqualTo(level1)

    stack.restore()
    assertThat(stack.depth).isEqualTo(1)
    assertThat(stack.current).isEqualTo(level1)

    stack.restore()
    assertThat(stack.depth).isEqualTo(0)
    assertThat(stack.current).isEqualTo(level0)
    assertFailsWith<IllegalStateException> { stack.restore() }

    // reset() clears nested saves and restores IDENTITY.
    stack.save()
    stack.translate(1f, 2f)
    stack.save()
    stack.reset()
    assertThat(stack.depth).isEqualTo(0)
    assertThat(stack.current).isEqualTo(Matrix2D.IDENTITY)
    assertFailsWith<IllegalStateException> { stack.restore() }
  }

  @Test
  fun equalsAndHashCode_negativeZeroEntries_matchesPositiveZeroAndPreservesIdentityLaw() {
    val negZeroIdentity = Matrix2D(1f, -0.0f, 0f, 0f, 1f, 0f)
    assertThat(negZeroIdentity).isEqualTo(Matrix2D.IDENTITY)
    assertThat(negZeroIdentity.hashCode()).isEqualTo(Matrix2D.IDENTITY.hashCode())
    assertThat(setOf(negZeroIdentity, Matrix2D.IDENTITY)).hasSize(1)

    val copiedNegZero = Matrix2D.IDENTITY.copy(m02 = -0.0f)
    assertThat(copiedNegZero).isEqualTo(Matrix2D.IDENTITY)
    assertThat(copiedNegZero.hashCode()).isEqualTo(Matrix2D.IDENTITY.hashCode())

    // All six matrix slots must treat -0.0f and +0.0f identically in equals and hashCode.
    val allZero = Matrix2D(0f, 0f, 0f, 0f, 0f, 0f)
    val slotVariants =
      listOf(
        Matrix2D(-0.0f, 0f, 0f, 0f, 0f, 0f),
        Matrix2D(0f, -0.0f, 0f, 0f, 0f, 0f),
        Matrix2D(0f, 0f, -0.0f, 0f, 0f, 0f),
        Matrix2D(0f, 0f, 0f, -0.0f, 0f, 0f),
        Matrix2D(0f, 0f, 0f, 0f, -0.0f, 0f),
        Matrix2D(0f, 0f, 0f, 0f, 0f, -0.0f),
      )
    for (variant in slotVariants) {
      assertThat(variant).isEqualTo(allZero)
      assertThat(variant.hashCode()).isEqualTo(allZero.hashCode())
      assertThat(setOf(variant, allZero)).hasSize(1)
    }

    // Algebraic identity laws hold when operands contain -0.0f.
    assertThat(negZeroIdentity.concat(Matrix2D.IDENTITY)).isEqualTo(negZeroIdentity)
    assertThat(Matrix2D.IDENTITY.concat(negZeroIdentity)).isEqualTo(negZeroIdentity)
    assertThat(negZeroIdentity.translate(0f, 0f)).isEqualTo(negZeroIdentity)

    // Negative control: distinct non-zero entry must remain unequal.
    val shifted = Matrix2D.IDENTITY.copy(m02 = 1f)
    assertThat(shifted).isNotEqualTo(Matrix2D.IDENTITY)
    assertThat(setOf(shifted, Matrix2D.IDENTITY)).hasSize(2)
  }
}
