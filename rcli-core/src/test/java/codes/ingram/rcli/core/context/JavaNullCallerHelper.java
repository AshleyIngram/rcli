package codes.ingram.rcli.core.context;

import androidx.compose.remote.core.RemoteContext;
import androidx.compose.remote.core.operations.BitmapData;
import androidx.compose.remote.core.operations.NamedVariable;

/**
 * Pure-Java test caller invoking every reference-parameter {@link RemoteContext} method with
 * {@code null} arguments to exercise JSpecify null-safety from Java bytecode callers.
 */
final class JavaNullCallerHelper {
  private JavaNullCallerHelper() {}

  static void invokeAllReferenceMethodsWithNull(RemoteContext context) {
    context.loadText(80, null);
    context.runAction(7, null);
    context.putObject(84, null);
    context.loadBitmap(81, BitmapData.ENCODING_INLINE, BitmapData.TYPE_PNG, 1, 1, null);
    context.loadPathData(82, 0, null);
    context.loadFont(83, null);
    context.runNamedAction(85, null);
    context.loadShader(10, null);
    context.addCollection(11, null);
    context.putDataMap(12, null);
    context.loadAnimatedFloat(13, null);
    context.listensTo(14, null);
    context.addTouchListener(null);
    context.loadVariableName(null, 15, NamedVariable.STRING_TYPE);
    context.setNamedColorOverride(null, 0);
    context.setNamedStringOverride(null, "v");
    context.setNamedStringOverride("k", null);
    context.clearNamedStringOverride(null);
    context.setNamedBooleanOverride(null, true);
    context.clearNamedBooleanOverride(null);
    context.setNamedIntegerOverride(null, 1);
    context.clearNamedIntegerOverride(null);
    context.setNamedFloatOverride(null, 1f);
    context.clearNamedFloatOverride(null);
    context.setNamedLong(null, 1L);
    context.setNamedDataOverride(null, "v");
    context.setNamedDataOverride("k", null);
    context.clearNamedDataOverride(null);
  }
}
