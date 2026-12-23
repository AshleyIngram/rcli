package codes.ingram.rcli.core.paint

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Immutable 2D affine transformation matrix stored in row-major order:
 * ```
 * | m00  m01  m02 |   | x |   | m00 * x + m01 * y + m02 |
 * | m10  m11  m12 | * | y | = | m10 * x + m11 * y + m12 |
 * |  0    0    1  |   | 1 |   |            1            |
 * ```
 *
 * Transform methods ([translate], [scale], [rotate], [skew]) perform post-concatenation (`this *
 * op`), matching Canvas and `PaintContext` local-space semantics: calling `IDENTITY.translate(10f,
 * 0f).scale(2f, 2f)` first scales local coordinates by 2 and then translates by 10, mapping `(1,
 * 0)` to `(12, 0)`.
 *
 * All six entries must be finite floats. [equals] and [hashCode] treat `-0.0f` and `+0.0f` as
 * identical across all entries.
 */
public data class Matrix2D(
  public val m00: Float,
  public val m01: Float,
  public val m02: Float,
  public val m10: Float,
  public val m11: Float,
  public val m12: Float,
) {
  init {
    requireFinite("m00", m00)
    requireFinite("m01", m01)
    requireFinite("m02", m02)
    requireFinite("m10", m10)
    requireFinite("m11", m11)
    requireFinite("m12", m12)
  }

  /**
   * Returns `true` when this matrix is a pure translation (unit scale, no rotation or skew) within
   * floating-point epsilon ([AXIS_ALIGNED_EPSILON]).
   */
  public val isAxisAlignedTranslation: Boolean
    get() =
      abs(m00 - 1f) <= AXIS_ALIGNED_EPSILON &&
        abs(m11 - 1f) <= AXIS_ALIGNED_EPSILON &&
        abs(m01) <= AXIS_ALIGNED_EPSILON &&
        abs(m10) <= AXIS_ALIGNED_EPSILON

  /**
   * Returns `true` when this matrix has no rotation or skew within floating-point epsilon
   * ([AXIS_ALIGNED_EPSILON]), leaving only axis-aligned scaling and translation.
   */
  public val isAxisAlignedScaleAndTranslate: Boolean
    get() = abs(m01) <= AXIS_ALIGNED_EPSILON && abs(m10) <= AXIS_ALIGNED_EPSILON

  /** Post-concatenates a translation by `([dx], [dy])` onto this matrix (`this * T(dx, dy)`). */
  public fun translate(dx: Float, dy: Float): Matrix2D {
    requireFinite("dx", dx)
    requireFinite("dy", dy)
    return concat(Matrix2D(1f, 0f, normalizeZero(dx), 0f, 1f, normalizeZero(dy)))
  }

  /**
   * Post-concatenates a scale by `([sx], [sy])` about `([pivotX], [pivotY])` onto this matrix
   * (`this * T(pivotX, pivotY) * S(sx, sy) * T(-pivotX, -pivotY)`).
   */
  public fun scale(sx: Float, sy: Float, pivotX: Float = 0f, pivotY: Float = 0f): Matrix2D {
    requireFinite("sx", sx)
    requireFinite("sy", sy)
    requireFinite("pivotX", pivotX)
    requireFinite("pivotY", pivotY)
    val tx = (pivotX.toDouble() * (1.0 - sx.toDouble())).toFloat()
    val ty = (pivotY.toDouble() * (1.0 - sy.toDouble())).toFloat()
    return concat(
      Matrix2D(
        m00 = normalizeZero(sx),
        m01 = 0f,
        m02 = normalizeZero(tx),
        m10 = 0f,
        m11 = normalizeZero(sy),
        m12 = normalizeZero(ty),
      ),
    )
  }

  /**
   * Post-concatenates a clockwise screen-space rotation of [degrees] about `([pivotX], [pivotY])`
   * onto this matrix (`this * T(pivotX, pivotY) * R(degrees) * T(-pivotX, -pivotY)`).
   */
  public fun rotate(degrees: Float, pivotX: Float = 0f, pivotY: Float = 0f): Matrix2D {
    requireFinite("degrees", degrees)
    requireFinite("pivotX", pivotX)
    requireFinite("pivotY", pivotY)
    val radians = degrees.toDouble() * (PI / 180.0)
    val cosVal = cos(radians)
    val sinVal = sin(radians)
    val px = pivotX.toDouble()
    val py = pivotY.toDouble()
    val tx = px - px * cosVal + py * sinVal
    val ty = py - px * sinVal - py * cosVal
    return concat(
      Matrix2D(
        m00 = normalizeZero(cosVal.toFloat()),
        m01 = normalizeZero((-sinVal).toFloat()),
        m02 = normalizeZero(tx.toFloat()),
        m10 = normalizeZero(sinVal.toFloat()),
        m11 = normalizeZero(cosVal.toFloat()),
        m12 = normalizeZero(ty.toFloat()),
      ),
    )
  }

  /** Post-concatenates a shear/skew by `([kx], [ky])` onto this matrix (`this * K(kx, ky)`). */
  public fun skew(kx: Float, ky: Float): Matrix2D {
    requireFinite("kx", kx)
    requireFinite("ky", ky)
    return concat(Matrix2D(1f, normalizeZero(kx), 0f, normalizeZero(ky), 1f, 0f))
  }

  /**
   * Post-concatenates [other] onto this matrix (`this * other`), so points mapped through the
   * result are transformed by [other] first and then by `this`.
   */
  public fun concat(other: Matrix2D): Matrix2D =
    Matrix2D(
      m00 = normalizeZero((m00.toDouble() * other.m00 + m01.toDouble() * other.m10).toFloat()),
      m01 = normalizeZero((m00.toDouble() * other.m01 + m01.toDouble() * other.m11).toFloat()),
      m02 =
        normalizeZero(
          (m00.toDouble() * other.m02 + m01.toDouble() * other.m12 + m02.toDouble()).toFloat(),
        ),
      m10 = normalizeZero((m10.toDouble() * other.m00 + m11.toDouble() * other.m10).toFloat()),
      m11 = normalizeZero((m10.toDouble() * other.m01 + m11.toDouble() * other.m11).toFloat()),
      m12 =
        normalizeZero(
          (m10.toDouble() * other.m02 + m11.toDouble() * other.m12 + m12.toDouble()).toFloat(),
        ),
    )

  /** Maps point `([x], [y])` and returns the transformed X coordinate. */
  public fun mapX(x: Float, y: Float): Float = normalizeZero(m00 * x + m01 * y + m02)

  /** Maps point `([x], [y])` and returns the transformed Y coordinate. */
  public fun mapY(x: Float, y: Float): Float = normalizeZero(m10 * x + m11 * y + m12)

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is Matrix2D) return false
    return normalizeZero(m00) == normalizeZero(other.m00) &&
      normalizeZero(m01) == normalizeZero(other.m01) &&
      normalizeZero(m02) == normalizeZero(other.m02) &&
      normalizeZero(m10) == normalizeZero(other.m10) &&
      normalizeZero(m11) == normalizeZero(other.m11) &&
      normalizeZero(m12) == normalizeZero(other.m12)
  }

  override fun hashCode(): Int {
    var result = normalizeZero(m00).hashCode()
    result = 31 * result + normalizeZero(m01).hashCode()
    result = 31 * result + normalizeZero(m02).hashCode()
    result = 31 * result + normalizeZero(m10).hashCode()
    result = 31 * result + normalizeZero(m11).hashCode()
    result = 31 * result + normalizeZero(m12).hashCode()
    return result
  }

  public companion object {
    private const val AXIS_ALIGNED_EPSILON: Float = 1e-5f

    /** Identity 2D affine matrix. */
    public val IDENTITY: Matrix2D = Matrix2D(1f, 0f, 0f, 0f, 1f, 0f)
  }
}

/**
 * Mutable save/restore stack of immutable [Matrix2D] transforms for `PaintContext` implementations.
 */
public class MatrixStack {
  private val saved: ArrayDeque<Matrix2D> = ArrayDeque()

  /** Active transformation matrix at the top of the stack. */
  public var current: Matrix2D = Matrix2D.IDENTITY
    private set

  /** Current save depth (`0` at the root level). */
  public val depth: Int
    get() = saved.size

  /** Pushes a snapshot of [current] onto the stack. */
  public fun save() {
    saved.addLast(current)
  }

  /** Restores the most recently saved matrix. Throws [IllegalStateException] if [depth] is `0`. */
  public fun restore() {
    check(saved.isNotEmpty()) { "Cannot restore MatrixStack when depth is 0" }
    current = saved.removeLast()
  }

  /** Applies [Matrix2D.translate] to [current]. */
  public fun translate(dx: Float, dy: Float) {
    current = current.translate(dx, dy)
  }

  /** Applies [Matrix2D.scale] to [current]. */
  public fun scale(sx: Float, sy: Float, pivotX: Float = 0f, pivotY: Float = 0f) {
    current = current.scale(sx, sy, pivotX, pivotY)
  }

  /** Applies [Matrix2D.rotate] to [current]. */
  public fun rotate(degrees: Float, pivotX: Float = 0f, pivotY: Float = 0f) {
    current = current.rotate(degrees, pivotX, pivotY)
  }

  /** Applies [Matrix2D.skew] to [current]. */
  public fun skew(kx: Float, ky: Float) {
    current = current.skew(kx, ky)
  }

  /** Clears all saved states and resets [current] to [Matrix2D.IDENTITY]. */
  public fun reset() {
    saved.clear()
    current = Matrix2D.IDENTITY
  }
}

internal fun normalizeZero(value: Float): Float = if (value == 0f) 0f else value

private fun requireFinite(name: String, value: Float) {
  require(value.isFinite()) { "$name must be finite, was $value" }
}
