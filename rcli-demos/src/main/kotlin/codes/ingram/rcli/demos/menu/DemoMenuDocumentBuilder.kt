package codes.ingram.rcli.demos.menu

import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.managers.RowLayout
import androidx.compose.remote.core.operations.layout.modifiers.ShapeType
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.actions.HostAction
import androidx.compose.remote.creation.modifiers.RecordingModifier
import codes.ingram.rcli.demos.catalog.DemoNode
import codes.ingram.rcli.demos.navigation.DemoMenuActions
import codes.ingram.rcli.demos.navigation.DemoScreen
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder
import codes.ingram.rcli.demos.pack.FONT_PX
import codes.ingram.rcli.demos.pack.demoThemedColor
import codes.ingram.rcli.demos.pack.mod

/**
 * Dogfooded RemoteCompose `.rc` document builder for interactive `:rcli-demos` category menus.
 *
 * Rows and footer buttons emit [HostAction]s matching [DemoMenuActions] and intentionally omit
 * `.focusable(...)` so [codes.ingram.rcli.demos.navigation.DemoNavigator] remains the single source
 * of truth for selection state.
 */
internal object DemoMenuDocumentBuilder {
  const val DEFAULT_ROWS: Int = 24
  const val CHROME_ROWS: Int = 6

  const val DARK_CANVAS_BG: Int = 0xFF0F172A.toInt()
  const val LIGHT_CANVAS_BG: Int = 0xFFF8FAFC.toInt()
  const val DARK_SELECTED_BG: Int = 0xFF1D4ED8.toInt()
  const val LIGHT_SELECTED_BG: Int = 0xFFDBEAFE.toInt()

  private const val KEYBIND_HINT: String =
    "↑↓ Move  Enter Open  Esc Back  t Theme  p Profile  q Quit"
  private const val CELL_WIDTH_PX: Int = 8
  private const val CELL_HEIGHT_PX: Int = 16
  private const val DESCRIPTION_HEIGHT_PX: Int = 32
  private const val BORDER_RADIUS_PX: Float = 8f
  private const val BORDER_WIDTH_PX: Float = 1f

  /**
   * Builds a dogfooded RemoteCompose `.rc` document representing [screen].
   *
   * [viewportRows] sizes the visible item window (`(viewportRows - CHROME_ROWS).coerceAtLeast(1)`)
   * around `screen.selectedIndex` so the highlighted row is always rendered inside the viewport.
   */
  fun build(screen: DemoScreen.Menu, viewportRows: Int = DEFAULT_ROWS): ByteArray {
    require(viewportRows > 0) { "viewportRows must be > 0, was $viewportRows" }
    val maxVisible = (viewportRows - CHROME_ROWS).coerceAtLeast(1)
    val windowRange =
      visibleRowRange(screen.category.children.size, screen.selectedIndex, maxVisible)
    return DemoDocumentBuilder.build("rcli Menu: ${screen.category.title}") {
      val palette = MenuPalette(this)
      root {
        column(
          mod()
            .fillMaxSize()
            .backgroundId(palette.canvasBg)
            .padding(CELL_WIDTH_PX, 0, CELL_WIDTH_PX, 0),
        ) {
          menuHeader(screen, windowRange, palette)
          menuList(screen, windowRange, palette)
          descriptionPane(screen.selected, palette)
          menuFooter(hasParent = screen.breadcrumb.size > 1, palette = palette)
        }
      }
    }
  }

  /** Computes the inclusive visible child index range `[start..end]` containing [selectedIndex]. */
  internal fun visibleRowRange(itemCount: Int, selectedIndex: Int, maxVisible: Int): IntRange {
    require(itemCount > 0) { "itemCount must be > 0, was $itemCount" }
    require(selectedIndex in 0 until itemCount) {
      "selectedIndex $selectedIndex out of 0..<$itemCount"
    }
    require(maxVisible > 0) { "maxVisible must be > 0, was $maxVisible" }
    if (itemCount <= maxVisible) return 0 until itemCount
    val start = (selectedIndex - maxVisible / 2).coerceIn(0, itemCount - maxVisible)
    return start until (start + maxVisible)
  }

  private fun RemoteComposeContext.menuHeader(
    screen: DemoScreen.Menu,
    windowRange: IntRange,
    palette: MenuPalette,
  ) {
    val breadcrumbText = screen.breadcrumb.joinToString(" > ") { it.title }
    val counterText = formatCounter(screen, windowRange)
    val headerMod =
      mod()
        .fillMaxWidth()
        .height(CELL_HEIGHT_PX)
        .backgroundId(palette.surfaceBg)
        .padding(CELL_WIDTH_PX, 0, CELL_WIDTH_PX, 0)
    row(headerMod, RowLayout.START, RowLayout.CENTER) {
      themedText(
        text = breadcrumbText,
        colorId = palette.accent,
        modifier = mod().horizontalWeight(1f).height(CELL_HEIGHT_PX),
        bold = true,
        overflow = CoreText.OVERFLOW_START_ELLIPSIS,
      )
      themedText(
        text = counterText,
        colorId = palette.fgMuted,
        modifier = mod().height(CELL_HEIGHT_PX),
      )
    }
  }

  private fun RemoteComposeContext.menuList(
    screen: DemoScreen.Menu,
    windowRange: IntRange,
    palette: MenuPalette,
  ) {
    val outerMod =
      mod()
        .fillMaxWidth()
        .verticalWeight(1f)
        .backgroundId(palette.surfaceBg)
        .dynamicBorder(
          BORDER_WIDTH_PX,
          BORDER_RADIUS_PX,
          palette.border,
          ShapeType.ROUNDED_RECTANGLE,
        )
        .padding(CELL_WIDTH_PX, CELL_HEIGHT_PX, CELL_WIDTH_PX, CELL_HEIGHT_PX)
    box(outerMod) {
      column(mod().fillMaxSize().verticalScroll(), ColumnLayout.START, ColumnLayout.TOP) {
        for (index in windowRange) {
          menuRow(
            child = screen.category.children[index],
            isSelected = index == screen.selectedIndex,
            palette = palette,
          )
        }
      }
    }
  }

  private fun RemoteComposeContext.menuRow(
    child: DemoNode,
    isSelected: Boolean,
    palette: MenuPalette,
  ) {
    val rowBg = if (isSelected) palette.selectedBg else palette.surfaceBg
    val titleColor = if (isSelected) palette.fgSelected else palette.fgPrimary
    val prefix = if (isSelected) "▶ " else "  "
    val badgeText =
      when (child) {
        is DemoNode.Category -> " [DIR ${child.children.size}]"
        is DemoNode.DemoEntry -> " [DEMO]"
      }
    val badgeColor =
      when {
        isSelected -> palette.fgSelected
        child is DemoNode.Category -> palette.dirBadge
        else -> palette.demoBadge
      }
    val rowMod =
      mod()
        .fillMaxWidth()
        .height(CELL_HEIGHT_PX)
        .backgroundId(rowBg)
        .onClick(HostAction(DemoMenuActions.open(child.id)))
    row(rowMod, RowLayout.START, RowLayout.CENTER) {
      themedText(
        text = "$prefix${child.title}",
        colorId = titleColor,
        modifier = mod().horizontalWeight(1f).height(CELL_HEIGHT_PX),
        bold = isSelected,
      )
      themedText(text = badgeText, colorId = badgeColor, modifier = mod().height(CELL_HEIGHT_PX))
    }
  }

  private fun RemoteComposeContext.descriptionPane(selected: DemoNode, palette: MenuPalette) {
    val headline =
      when (selected) {
        is DemoNode.Category -> {
          val noun = if (selected.totalDemoCount == 1) "demo" else "demos"
          "${selected.title} (${selected.totalDemoCount} $noun)"
        }
        is DemoNode.DemoEntry ->
          if (selected.tags.isNotEmpty()) {
            "${selected.title} [${selected.tags.joinToString(", ")}]"
          } else {
            selected.title
          }
      }
    val paneMod =
      mod()
        .fillMaxWidth()
        .height(DESCRIPTION_HEIGHT_PX)
        .backgroundId(palette.surfaceBg)
        .padding(CELL_WIDTH_PX, 0, CELL_WIDTH_PX, 0)
    column(paneMod) {
      themedText(
        text = headline,
        colorId = palette.accent,
        modifier = mod().fillMaxWidth().height(CELL_HEIGHT_PX),
        bold = true,
      )
      themedText(
        text = selected.description,
        colorId = palette.fgMuted,
        modifier = mod().fillMaxWidth().height(CELL_HEIGHT_PX),
      )
    }
  }

  private fun RemoteComposeContext.menuFooter(hasParent: Boolean, palette: MenuPalette) {
    val footerMod =
      mod()
        .fillMaxWidth()
        .height(CELL_HEIGHT_PX)
        .backgroundId(palette.canvasBg)
        .padding(CELL_WIDTH_PX, 0, CELL_WIDTH_PX, 0)
    row(footerMod, RowLayout.START, RowLayout.CENTER) {
      themedText(
        text = KEYBIND_HINT,
        colorId = palette.fgMuted,
        modifier = mod().horizontalWeight(1f).height(CELL_HEIGHT_PX),
      )
      if (hasParent) {
        footerButton("[ Back ]", DemoMenuActions.BACK, palette)
        box(mod().width(CELL_WIDTH_PX).height(CELL_HEIGHT_PX))
      }
      footerButton("[ Quit ]", DemoMenuActions.QUIT, palette)
    }
  }

  private fun RemoteComposeContext.footerButton(
    label: String,
    actionName: String,
    palette: MenuPalette,
  ) {
    val buttonMod =
      mod().height(CELL_HEIGHT_PX).backgroundId(palette.buttonBg).onClick(HostAction(actionName))
    box(buttonMod) {
      themedText(
        text = label,
        colorId = palette.fgPrimary,
        modifier = mod().height(CELL_HEIGHT_PX),
        bold = true,
      )
    }
  }

  private fun RemoteComposeContext.themedText(
    text: String,
    colorId: Short,
    modifier: RecordingModifier,
    bold: Boolean = false,
    overflow: Int = CoreText.OVERFLOW_ELLIPSIS,
  ) {
    text(
      text,
      modifier = modifier,
      colorId = colorId.toInt(),
      fontSize = FONT_PX,
      fontWeight = if (bold) 700f else 400f,
      overflow = overflow,
      maxLines = 1,
    )
  }

  private fun formatCounter(screen: DemoScreen.Menu, windowRange: IntRange): String {
    val arrows = buildString {
      if (windowRange.first > 0) append('▲')
      if (windowRange.last < screen.category.children.lastIndex) append('▼')
    }
    return buildString {
      append(' ')
      append(screen.selectedIndex + 1)
      append('/')
      append(screen.category.children.size)
      if (arrows.isNotEmpty()) {
        append(' ')
        append(arrows)
      }
    }
  }

  private class MenuPalette(context: RemoteComposeContext) {
    val canvasBg: Short = context.demoThemedColor(LIGHT_CANVAS_BG, DARK_CANVAS_BG)
    val surfaceBg: Short = context.demoThemedColor(0xFFE2E8F0.toInt(), 0xFF1E293B.toInt())
    val selectedBg: Short = context.demoThemedColor(LIGHT_SELECTED_BG, DARK_SELECTED_BG)
    val border: Short = context.demoThemedColor(0xFF64748B.toInt(), 0xFF38BDF8.toInt())
    val accent: Short = context.demoThemedColor(0xFF1D4ED8.toInt(), 0xFF38BDF8.toInt())
    val fgPrimary: Short = context.demoThemedColor(0xFF0F172A.toInt(), 0xFFF8FAFC.toInt())
    val fgSelected: Short = context.demoThemedColor(0xFF0F172A.toInt(), 0xFFFFFFFF.toInt())
    val fgMuted: Short = context.demoThemedColor(0xFF475569.toInt(), 0xFF94A3B8.toInt())
    val dirBadge: Short = context.demoThemedColor(0xFF0F766E.toInt(), 0xFF34D399.toInt())
    val demoBadge: Short = context.demoThemedColor(0xFF6D28D9.toInt(), 0xFFA78BFA.toInt())
    val buttonBg: Short = context.demoThemedColor(0xFFCBD5E1.toInt(), 0xFF334155.toInt())
  }
}
