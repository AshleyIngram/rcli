package codes.ingram.rcli.core.player

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.focus.FocusManager
import androidx.compose.remote.core.operations.layout.CanvasContent
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.Container
import androidx.compose.remote.core.operations.layout.LayoutComponent
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleLookupOperation
import androidx.compose.remote.core.operations.layout.PropertyKeys

/**
 * Resolves the component ID of the currently focused visible focusable component in [context], or
 * `null` if no document/root layout is active or no component currently has focus.
 */
internal fun resolveFocusedComponentId(context: RemoteContext?): Int? {
  val document = context?.document ?: return null
  val focusManager = document.focusManager
  val root = document.rootLayoutComponent
  if (root == null || !focusManager.hasFocusedComponent(context)) return null
  val focusable = ArrayList<Component>()
  collectFocusableComponents(context, root, focusable)
  val lookups = LinkedHashMap<Component, MutableList<PropertyBundleLookupOperation>>()
  collectFocusedLookups(document, document.operations, lookups)
  val byLookup = focusable.firstOrNull { comp ->
    val list = lookups[comp]
    !list.isNullOrEmpty() && context.getInteger(list.first().valueId) != 0
  }
  val focusedBounds = FloatArray(4)
  val candidateBounds = FloatArray(4)
  return byLookup?.componentId
    ?: if (focusManager.getFocusedBounds(context, focusedBounds)) {
      focusable
        .firstOrNull { comp ->
          lookups[comp].isNullOrEmpty() &&
            computeComponentBounds(comp, candidateBounds) &&
            candidateBounds.contentEquals(focusedBounds)
        }
        ?.componentId
    } else {
      null
    }
}

private fun collectFocusableComponents(
  context: RemoteContext,
  component: Component,
  out: MutableList<Component>,
) {
  if (!Component.Visibility.isVisible(component.getMeasureVisibility(context))) return
  val bundle = component.propertyBundle
  if (
    bundle != null &&
      bundle.hasProperty(PropertyKeys.FOCUSED) &&
      bundle.getValue(PropertyKeys.CAN_FOCUS, FocusManager.CAN_FOCUS_TRUE) != 0
  ) {
    out.add(component)
  }
  if (component is LayoutComponent) {
    for (child in component.childrenComponents) collectFocusableComponents(context, child, out)
  } else {
    for (op in component.list) if (op is Component) collectFocusableComponents(context, op, out)
  }
}

private fun collectFocusedLookups(
  document: CoreDocument,
  operations: List<Operation>?,
  out: MutableMap<Component, MutableList<PropertyBundleLookupOperation>>,
) {
  if (operations == null) return
  for (op in operations) {
    if (op is PropertyBundleLookupOperation && op.propertyId == PropertyKeys.FOCUSED) {
      val raw = document.getComponent(op.componentId)
      val target = if (raw is LayoutComponentContent || raw is CanvasContent) raw.parent else raw
      if (target != null) out.getOrPut(target) { ArrayList(1) }.add(op)
    }
    if (op is Container) collectFocusedLookups(document, op.list, out)
  }
}

private fun computeComponentBounds(component: Component, out: FloatArray): Boolean {
  val width = component.width
  val height = component.height
  if (width <= 0f || height <= 0f) return false
  var x = 0f
  var y = 0f
  var current: Component? = component
  while (current != null) {
    x += current.x
    y += current.y
    if (current is LayoutComponent && current !== component) {
      x += current.paddingLeft + current.scrollX
      y += current.paddingTop + current.scrollY
    }
    current = current.parent
  }
  out[0] = x
  out[1] = y
  out[2] = x + width
  out[3] = y + height
  return true
}
