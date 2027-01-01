package codes.ingram.rcli.conformance.schema

import androidx.compose.remote.creation.Rc
import codes.ingram.rcli.core.context.SystemColorPalette
import com.google.common.truth.Truth.assertThat
import java.lang.reflect.Modifier
import kotlin.test.Test

class AndroidMaterialColorPaletteConformanceTest {
  @Test
  fun androidMaterialPalette_allRcAndroidColorsConstants_resolveGroupAndNamedTokens() {
    val palette = SystemColorPalette.ANDROID_MATERIAL
    val fields =
      Rc.AndroidColors::class.java.declaredFields.filter { field ->
        Modifier.isStatic(field.modifiers) && field.type == Short::class.javaPrimitiveType
      }
    assertThat(fields).hasSize(196)
    for (field in fields) {
      val index = field.getShort(null)
      val expectedName = "color." + field.name.lowercase()
      val groupColor = palette.resolveGroupColor(Rc.AndroidColors.GROUP, index)
      val namedColor = palette.resolveNamedColor(expectedName)
      assertThat(groupColor).isNotNull()
      assertThat(namedColor).isEqualTo(groupColor)
    }
  }
}
