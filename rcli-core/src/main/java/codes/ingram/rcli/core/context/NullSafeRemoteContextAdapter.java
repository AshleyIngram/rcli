package codes.ingram.rcli.core.context;

import androidx.compose.remote.core.RemoteClock;
import androidx.compose.remote.core.RemoteContext;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

/**
 * Package-sealed adapter extending {@link RemoteContext} to accept nullable runtime arguments from
 * upstream Java operations whose bytecode can violate JSpecify {@code @NonNull} annotations (for
 * example, {@code TextLookupInt.apply} passing {@code getText(id)} directly to {@code loadText}, or
 * Java callers passing {@code null} metadata/objects/arrays).
 */
public abstract class NullSafeRemoteContextAdapter extends RemoteContext {
  NullSafeRemoteContextAdapter(@NonNull RemoteClock clock) {
    super(clock);
  }

  @Override
  public final void loadText(int id, @Nullable String text) {
    onLoadText(id, text);
  }

  /** Null-safe delegate invoked by {@link #loadText(int, String)}. */
  protected abstract void onLoadText(int id, @Nullable String text);

  @Override
  public final void runAction(int id, @Nullable String metadata) {
    onRunAction(id, metadata);
  }

  /** Null-safe delegate invoked by {@link #runAction(int, String)}. */
  protected abstract void onRunAction(int id, @Nullable String metadata);

  @Override
  public final void putObject(int id, @Nullable Object value) {
    onPutObject(id, value);
  }

  /** Null-safe delegate invoked by {@link #putObject(int, Object)}. */
  protected abstract void onPutObject(int id, @Nullable Object value);

  @Override
  public final void loadBitmap(
      int imageId, short encoding, short type, int width, int height, byte @Nullable [] bitmap) {
    onLoadBitmap(imageId, encoding, type, width, height, bitmap);
  }

  /** Null-safe delegate invoked by {@link #loadBitmap(int, short, short, int, int, byte[])}. */
  protected abstract void onLoadBitmap(
      int imageId, short encoding, short type, int width, int height, byte @Nullable [] bitmap);

  @Override
  public final void loadPathData(int instanceId, int winding, float @Nullable [] floatPath) {
    onLoadPathData(instanceId, winding, floatPath);
  }

  /** Null-safe delegate invoked by {@link #loadPathData(int, int, float[])}. */
  protected abstract void onLoadPathData(int instanceId, int winding, float @Nullable [] floatPath);

  @Override
  public final void loadFont(int id, byte @Nullable [] data) {
    onLoadFont(id, data);
  }

  /** Null-safe delegate invoked by {@link #loadFont(int, byte[])}. */
  protected abstract void onLoadFont(int id, byte @Nullable [] data);

  /** Invokes {@link RemoteContext#loadFont(int, byte[])} to register upstream {@code FontInfo}. */
  protected final void superLoadFont(int id, byte @NonNull [] data) {
    super.loadFont(id, data);
  }

  /** Updates {@code mRemoteComposeState}'s object map without Kotlin non-null parameter checks. */
  protected final void updateStateObject(int id, @Nullable Object value) {
    mRemoteComposeState.updateObject(id, value);
  }
}
