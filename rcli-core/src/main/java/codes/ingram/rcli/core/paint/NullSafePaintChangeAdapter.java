package codes.ingram.rcli.core.paint;

import androidx.compose.remote.core.operations.paint.PaintChangeAdapter;
import org.jspecify.annotations.Nullable;

/**
 * Base adapter extending {@link PaintChangeAdapter} to accept nullable runtime arguments from
 * {@code PaintBundle.applyPaintChange} where upstream JSpecify {@code @NonNull} annotations are
 * violated at runtime (for example, an unresolved named font ID from {@code
 * PaintContext.getText(int)}).
 */
public abstract class NullSafePaintChangeAdapter extends PaintChangeAdapter {
  NullSafePaintChangeAdapter() {}

  @Override
  public final void setTypeFace(@Nullable String fontType, int weight, boolean italic) {
    onSetTypeFace(fontType, weight, italic);
  }

  /** Null-safe delegate invoked by {@link #setTypeFace(String, int, boolean)}. */
  protected abstract void onSetTypeFace(@Nullable String fontType, int weight, boolean italic);

  @Override
  public final void setFontVariationAxes(
      @Nullable String @Nullable [] tags, float @Nullable [] values) {
    onSetFontVariationAxes(tags, values);
  }

  /** Null-safe delegate invoked by {@link #setFontVariationAxes(String[], float[])}. */
  protected abstract void onSetFontVariationAxes(
      @Nullable String @Nullable [] tags, float @Nullable [] values);
}
