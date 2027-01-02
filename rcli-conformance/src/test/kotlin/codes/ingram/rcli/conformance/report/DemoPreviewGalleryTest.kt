package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.demos.catalog.DemoCatalog
import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DemoPreviewGalleryTest {
  @Test
  fun renderPng_animatedDemo_returnsSameBytesForSameTimeOnly() {
    val clock = DemoCatalog.default.findDemoById("animations-clock-and-wave")!!

    val first = DemoPreviewGallery.renderPng(clock)

    assertThat(DemoPreviewGallery.renderPng(clock)).isEqualTo(first)
    assertThat(DemoPreviewGallery.renderPng(clock, settleMillis = 0L)).isNotEqualTo(first)
  }

  @Test
  fun writeAll_directoryWithRemovedDemo_leavesOnlyCurrentDemos(@TempDir outDir: Path) {
    Files.writeString(outDir.resolve("removed-demo.png"), "old")
    val demos = DemoCatalog.default.allDemos().take(2)

    DemoPreviewGallery.writeAll(outDir, demos)

    assertThat(outDir.toFile().list()!!.toList())
      .containsExactlyElementsIn(demos.map { "${it.id}.png" })
  }
}
