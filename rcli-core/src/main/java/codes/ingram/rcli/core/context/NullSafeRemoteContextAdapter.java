package codes.ingram.rcli.core.context;

import androidx.compose.remote.core.RemoteClock;
import androidx.compose.remote.core.RemoteContext;
import androidx.compose.remote.core.TouchListener;
import androidx.compose.remote.core.VariableSupport;
import androidx.compose.remote.core.operations.FloatExpression;
import androidx.compose.remote.core.operations.ShaderData;
import androidx.compose.remote.core.operations.utilities.ArrayAccess;
import androidx.compose.remote.core.operations.utilities.DataMap;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

/**
 * Package-sealed adapter extending {@link RemoteContext} to accept nullable runtime arguments from
 * upstream Java operations and Java callers whose bytecode can violate JSpecify {@code @NonNull}
 * annotations (for example, {@code TextLookupInt.apply} passing {@code getText(id)} directly to
 * {@code loadText}, or Java callers passing {@code null} metadata, listeners, objects, arrays, or
 * variable names).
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

  @Override
  public final void loadShader(int id, @Nullable ShaderData value) {
    onLoadShader(id, value);
  }

  /** Null-safe delegate invoked by {@link #loadShader(int, ShaderData)}. */
  protected abstract void onLoadShader(int id, @Nullable ShaderData value);

  @Override
  public final void addCollection(int id, @Nullable ArrayAccess collection) {
    onAddCollection(id, collection);
  }

  /** Null-safe delegate invoked by {@link #addCollection(int, ArrayAccess)}. */
  protected abstract void onAddCollection(int id, @Nullable ArrayAccess collection);

  @Override
  public final void putDataMap(int id, @Nullable DataMap map) {
    onPutDataMap(id, map);
  }

  /** Null-safe delegate invoked by {@link #putDataMap(int, DataMap)}. */
  protected abstract void onPutDataMap(int id, @Nullable DataMap map);

  @Override
  public final void loadAnimatedFloat(int id, @Nullable FloatExpression animatedFloat) {
    onLoadAnimatedFloat(id, animatedFloat);
  }

  /** Null-safe delegate invoked by {@link #loadAnimatedFloat(int, FloatExpression)}. */
  protected abstract void onLoadAnimatedFloat(int id, @Nullable FloatExpression animatedFloat);

  @Override
  public final void listensTo(int id, @Nullable VariableSupport variableSupport) {
    onListensTo(id, variableSupport);
  }

  /** Null-safe delegate invoked by {@link #listensTo(int, VariableSupport)}. */
  protected abstract void onListensTo(int id, @Nullable VariableSupport variableSupport);

  @Override
  public final void addTouchListener(@Nullable TouchListener touchListener) {
    onAddTouchListener(touchListener);
  }

  /** Null-safe delegate invoked by {@link #addTouchListener(TouchListener)}. */
  protected abstract void onAddTouchListener(@Nullable TouchListener touchListener);

  @Override
  public final void loadVariableName(@Nullable String varName, int varId, int varType) {
    onLoadVariableName(varName, varId, varType);
  }

  /** Null-safe delegate invoked by {@link #loadVariableName(String, int, int)}. */
  protected abstract void onLoadVariableName(@Nullable String varName, int varId, int varType);

  @Override
  public final void setNamedColorOverride(@Nullable String colorName, int color) {
    onSetNamedColorOverride(colorName, color);
  }

  /** Null-safe delegate invoked by {@link #setNamedColorOverride(String, int)}. */
  protected abstract void onSetNamedColorOverride(@Nullable String colorName, int color);

  @Override
  public final void setNamedStringOverride(@Nullable String stringName, @Nullable String value) {
    onSetNamedStringOverride(stringName, value);
  }

  /** Null-safe delegate invoked by {@link #setNamedStringOverride(String, String)}. */
  protected abstract void onSetNamedStringOverride(
      @Nullable String stringName, @Nullable String value);

  @Override
  public final void clearNamedStringOverride(@Nullable String stringName) {
    onClearNamedStringOverride(stringName);
  }

  /** Null-safe delegate invoked by {@link #clearNamedStringOverride(String)}. */
  protected abstract void onClearNamedStringOverride(@Nullable String stringName);

  @Override
  public final void setNamedBooleanOverride(@Nullable String booleanName, boolean value) {
    onSetNamedBooleanOverride(booleanName, value);
  }

  /** Null-safe delegate invoked by {@link #setNamedBooleanOverride(String, boolean)}. */
  protected abstract void onSetNamedBooleanOverride(@Nullable String booleanName, boolean value);

  @Override
  public final void clearNamedBooleanOverride(@Nullable String booleanName) {
    onClearNamedBooleanOverride(booleanName);
  }

  /** Null-safe delegate invoked by {@link #clearNamedBooleanOverride(String)}. */
  protected abstract void onClearNamedBooleanOverride(@Nullable String booleanName);

  @Override
  public final void setNamedIntegerOverride(@Nullable String integerName, int value) {
    onSetNamedIntegerOverride(integerName, value);
  }

  /** Null-safe delegate invoked by {@link #setNamedIntegerOverride(String, int)}. */
  protected abstract void onSetNamedIntegerOverride(@Nullable String integerName, int value);

  @Override
  public final void clearNamedIntegerOverride(@Nullable String integerName) {
    onClearNamedIntegerOverride(integerName);
  }

  /** Null-safe delegate invoked by {@link #clearNamedIntegerOverride(String)}. */
  protected abstract void onClearNamedIntegerOverride(@Nullable String integerName);

  @Override
  public final void setNamedFloatOverride(@Nullable String floatName, float value) {
    onSetNamedFloatOverride(floatName, value);
  }

  /** Null-safe delegate invoked by {@link #setNamedFloatOverride(String, float)}. */
  protected abstract void onSetNamedFloatOverride(@Nullable String floatName, float value);

  @Override
  public final void clearNamedFloatOverride(@Nullable String floatName) {
    onClearNamedFloatOverride(floatName);
  }

  /** Null-safe delegate invoked by {@link #clearNamedFloatOverride(String)}. */
  protected abstract void onClearNamedFloatOverride(@Nullable String floatName);

  @Override
  public final void setNamedLong(@Nullable String name, long value) {
    onSetNamedLong(name, value);
  }

  /** Null-safe delegate invoked by {@link #setNamedLong(String, long)}. */
  protected abstract void onSetNamedLong(@Nullable String name, long value);

  @Override
  public final void setNamedDataOverride(@Nullable String dataName, @Nullable Object value) {
    onSetNamedDataOverride(dataName, value);
  }

  /** Null-safe delegate invoked by {@link #setNamedDataOverride(String, Object)}. */
  protected abstract void onSetNamedDataOverride(@Nullable String dataName, @Nullable Object value);

  @Override
  public final void clearNamedDataOverride(@Nullable String dataName) {
    onClearNamedDataOverride(dataName);
  }

  /** Null-safe delegate invoked by {@link #clearNamedDataOverride(String)}. */
  protected abstract void onClearNamedDataOverride(@Nullable String dataName);

  /** Invokes {@link RemoteContext#loadFont(int, byte[])} to register upstream {@code FontInfo}. */
  protected final void superLoadFont(int id, byte @NonNull [] data) {
    super.loadFont(id, data);
  }

  /** Updates {@code mRemoteComposeState}'s object map without Kotlin non-null parameter checks. */
  protected final void updateStateObject(int id, @Nullable Object value) {
    mRemoteComposeState.updateObject(id, value);
  }
}
