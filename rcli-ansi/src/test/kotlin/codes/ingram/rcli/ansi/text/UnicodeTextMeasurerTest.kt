package codes.ingram.rcli.ansi.text

import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class UnicodeTextMeasurerTest {
  private val metrics = TerminalMetrics(columns = 80, rows = 24)

  @Test
  fun displayWidth_asciiPrintable_returnsCharacterCount() {
    val text = "Hello, rcli 123!"
    val clusters = UnicodeTextMeasurer.graphemes(text)
    assertThat(clusters).hasSize(text.length)
    assertThat(clusters.all { it.displayWidth == 1 }).isTrue()
    assertThat(UnicodeTextMeasurer.displayWidth(text)).isEqualTo(text.length)
  }

  @Test
  fun graphemes_emptyString_returnsEmptyListAndZeroWidth() {
    assertThat(UnicodeTextMeasurer.graphemes("")).isEmpty()
    assertThat(UnicodeTextMeasurer.displayWidth("")).isEqualTo(0)
  }

  @Test
  fun displayWidth_cjkAndFullwidth_returnsTwoCellsPerCluster() {
    val cjk = "漢字かな한글"
    val fullwidth = "\uFF21\uFF22\u3002" // Fullwidth A, B, ideographic full stop
    assertThat(UnicodeTextMeasurer.graphemes(cjk)).hasSize(6)
    assertThat(UnicodeTextMeasurer.displayWidth(cjk)).isEqualTo(12)
    assertThat(UnicodeTextMeasurer.graphemes(fullwidth)).hasSize(3)
    assertThat(UnicodeTextMeasurer.displayWidth(fullwidth)).isEqualTo(6)
    // Negative control: halfwidth Katakana stays 1 cell each.
    assertThat(UnicodeTextMeasurer.displayWidth("\uFF71\uFF72")).isEqualTo(2)
  }

  @Test
  fun graphemes_combiningDiacritic_preservesClusterAndBaseWidth() {
    val latinCombined = "e\u0301"
    val latinClusters = UnicodeTextMeasurer.graphemes(latinCombined)
    assertThat(latinClusters).containsExactly(GraphemeCluster("e\u0301", 1))
    assertThat(UnicodeTextMeasurer.displayWidth("cafe\u0301")).isEqualTo(4)

    val cjkCombined = "漢\u0301"
    assertThat(UnicodeTextMeasurer.graphemes(cjkCombined))
      .containsExactly(GraphemeCluster("漢\u0301", 2))

    // Negative control: standalone combining mark has width 0.
    assertThat(UnicodeTextMeasurer.graphemes("\u0301"))
      .containsExactly(GraphemeCluster("\u0301", 0))
    assertThat(UnicodeTextMeasurer.displayWidth("\u0301")).isEqualTo(0)
  }

  @Test
  fun graphemes_zwjEmojiFamily_countsAsSingleDoubleWidthCluster() {
    val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
    val clusters = UnicodeTextMeasurer.graphemes(family)
    assertThat(clusters).containsExactly(GraphemeCluster(family, 2))
    assertThat(UnicodeTextMeasurer.displayWidth(family)).isEqualTo(2)

    // Negative control: non-emoji ASCII followed by ZWJ is not promoted to width 2.
    assertThat(UnicodeTextMeasurer.displayWidth("a\u200D")).isEqualTo(1)
  }

  @Test
  fun graphemes_regionalIndicatorFlags_countsFlagPairAsTwoCells() {
    val flags = "\uD83C\uDDFA\uD83C\uDDF8\uD83C\uDDEF\uD83C\uDDF5" // US + JP flags
    val clusters = UnicodeTextMeasurer.graphemes(flags)
    assertThat(clusters).hasSize(2)
    assertThat(clusters.map { it.displayWidth }).containsExactly(2, 2)
    assertThat(UnicodeTextMeasurer.displayWidth(flags)).isEqualTo(4)

    // Flag pair combines two wide regional indicators into a single 2-cell cluster (not 4 cells).
    val singleFlag = "\uD83C\uDDFA\uD83C\uDDF8"
    assertThat(UnicodeTextMeasurer.graphemes(singleFlag))
      .containsExactly(GraphemeCluster(singleFlag, 2))
    // Negative control: plain ASCII country code stays two separate 1-cell clusters.
    assertThat(UnicodeTextMeasurer.graphemes("US"))
      .containsExactly(GraphemeCluster("U", 1), GraphemeCluster("S", 1))
      .inOrder()
  }

  @Test
  fun displayWidth_variationSelectors_switchesBetweenEmojiAndTextWidth() {
    // Heart U+2764 defaults to text presentation (1), VS16 forces emoji (2), VS15 keeps text (1).
    assertThat(UnicodeTextMeasurer.displayWidth("\u2764")).isEqualTo(1)
    assertThat(UnicodeTextMeasurer.displayWidth("\u2764\uFE0F")).isEqualTo(2)
    assertThat(UnicodeTextMeasurer.displayWidth("\u2764\uFE0E")).isEqualTo(1)

    // Grinning face U+1F600 defaults to emoji presentation (2), VS15 forces text presentation (1).
    assertThat(UnicodeTextMeasurer.displayWidth("\uD83D\uDE00")).isEqualTo(2)
    assertThat(UnicodeTextMeasurer.displayWidth("\uD83D\uDE00\uFE0E")).isEqualTo(1)

    // Negative controls: standalone selectors have width 0; VS16 on ASCII 'a' stays width 1.
    assertThat(UnicodeTextMeasurer.displayWidth("\uFE0F")).isEqualTo(0)
    assertThat(UnicodeTextMeasurer.displayWidth("\uFE0E")).isEqualTo(0)
    assertThat(UnicodeTextMeasurer.displayWidth("a\uFE0F")).isEqualTo(1)
  }

  @Test
  fun graphemes_keycapSequence_countsAsSingleDoubleWidthCluster() {
    val keycapOne = "1\uFE0F\u20E3"
    val keycapHash = "#\u20E3"
    assertThat(UnicodeTextMeasurer.graphemes(keycapOne))
      .containsExactly(GraphemeCluster(keycapOne, 2))
    assertThat(UnicodeTextMeasurer.graphemes(keycapHash))
      .containsExactly(GraphemeCluster(keycapHash, 2))

    // Negative control: standalone combining enclosing keycap has width 0.
    assertThat(UnicodeTextMeasurer.displayWidth("\u20E3")).isEqualTo(0)
  }

  @Test
  fun displayWidth_vs15OnWideAndZwj_preservesDoubleWidth() {
    assertThat(UnicodeTextMeasurer.displayWidth("漢\uFE0E")).isEqualTo(2)
    assertThat(UnicodeTextMeasurer.displayWidth("\uFF21\uFE0E")).isEqualTo(2)
    assertThat(UnicodeTextMeasurer.displayWidth("\uD83C\uDFF3\uFE0E\u200D\uD83C\uDF08"))
      .isEqualTo(2)

    // Negative controls: non-ZWJ emoji with VS15 narrow to text presentation width 1.
    assertThat(UnicodeTextMeasurer.displayWidth("\u2764\uFE0E")).isEqualTo(1)
    assertThat(UnicodeTextMeasurer.displayWidth("\u2600\uFE0E")).isEqualTo(1)
    assertThat(UnicodeTextMeasurer.displayWidth("\uD83D\uDE00\uFE0E")).isEqualTo(1)
  }

  @Test
  fun displayWidth_vs16AndKeycapBases_gatesDoubleWidthStrictly() {
    // ASCII keycap bases with VS16 alone (no U+20E3) stay single-width.
    assertThat(UnicodeTextMeasurer.displayWidth("1\uFE0F")).isEqualTo(1)
    assertThat(UnicodeTextMeasurer.displayWidth("#\uFE0F")).isEqualTo(1)
    assertThat(UnicodeTextMeasurer.displayWidth("*\uFE0F")).isEqualTo(1)
    // Non-keycap base + U+20E3 stays single-width.
    assertThat(UnicodeTextMeasurer.displayWidth("a\u20E3")).isEqualTo(1)

    // Positive controls: true Extended_Pictographic + VS16 and valid keycaps remain double-width.
    assertThat(UnicodeTextMeasurer.displayWidth("\u2764\uFE0F")).isEqualTo(2)
    assertThat(UnicodeTextMeasurer.displayWidth("\u2600\uFE0F")).isEqualTo(2)
    assertThat(UnicodeTextMeasurer.displayWidth("1\uFE0F\u20E3")).isEqualTo(2)
    assertThat(UnicodeTextMeasurer.displayWidth("#\uFE0F\u20E3")).isEqualTo(2)
    assertThat(UnicodeTextMeasurer.displayWidth("*\uFE0F\u20E3")).isEqualTo(2)
  }

  @Test
  fun displayWidth_controlAndIgnorableChars_returnsZeroWidth() {
    val invisible = "\u0000\t\r\n\u001B\u007F\u200B\u200C\u200D\uFEFF\u200E\u00AD"
    assertThat(UnicodeTextMeasurer.displayWidth(invisible)).isEqualTo(0)
    assertThat(UnicodeTextMeasurer.displayWidth("a\u200Bb")).isEqualTo(2)
  }

  @Test
  fun sliceText_negativeEndAndOutOfRangeBounds_clampsSafely() {
    assertThat(UnicodeTextMeasurer.sliceText("hello", 0, -1)).isEqualTo("hello")
    assertThat(UnicodeTextMeasurer.sliceText("hello", 2, -1)).isEqualTo("llo")
    assertThat(UnicodeTextMeasurer.sliceText("hello", 1, 999)).isEqualTo("ello")
    assertThat(UnicodeTextMeasurer.sliceText("hello", -5, 3)).isEqualTo("hel")
    assertThat(UnicodeTextMeasurer.sliceText("hello", 4, 2)).isEqualTo("")
    assertThat(UnicodeTextMeasurer.sliceText("hello", 10, -1)).isEqualTo("")
    assertThat(UnicodeTextMeasurer.sliceText("", 0, -1)).isEqualTo("")
  }

  @Test
  fun measureBounds_nonEmptyAndEmptySlices_writesBaselineRelativeBounds() {
    val bounds = FloatArray(4)

    UnicodeTextMeasurer.measureBounds("Hi漢", 0, -1, metrics, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, -16f, 32f, 0f).inOrder()

    // Sub-slice with explicit end excludes trailing wide char.
    UnicodeTextMeasurer.measureBounds("Hi漢", 0, 2, metrics, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, -16f, 16f, 0f).inOrder()

    // Empty slice preserves baseline height -cellPixelHeight with zero width.
    UnicodeTextMeasurer.measureBounds("", 0, -1, metrics, bounds)
    assertThat(bounds).usingExactEquality().containsExactly(0f, -16f, 0f, 0f).inOrder()
  }

  @Test
  fun measureBounds_undersizedBoundsArray_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> {
      UnicodeTextMeasurer.measureBounds("abc", 0, -1, metrics, FloatArray(3))
    }
  }

  @Test
  fun graphemes_concurrentMultiThreadedCalls_producesDeterministicResults() {
    val sample =
      "Hello 漢字 e\u0301 \uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67 " +
        "\uD83C\uDDFA\uD83C\uDDF8 שלום"
    val expectedWidth = UnicodeTextMeasurer.displayWidth(sample)
    val expectedLayout =
      UnicodeTextMeasurer.layoutText(
        text = sample,
        metrics = metrics,
        options = TextLayoutOptions(maxWidthPx = 80f),
      )

    val threadCount = 8
    val iterationsPerThread = 150
    val startLatch = CountDownLatch(1)
    val pool = Executors.newFixedThreadPool(threadCount)
    try {
      val futures =
        (0 until threadCount).map {
          pool.submit(
            Callable {
              startLatch.await(5, TimeUnit.SECONDS)
              repeat(iterationsPerThread) {
                assertThat(UnicodeTextMeasurer.displayWidth(sample)).isEqualTo(expectedWidth)
                val layout =
                  UnicodeTextMeasurer.layoutText(
                    text = sample,
                    metrics = metrics,
                    options = TextLayoutOptions(maxWidthPx = 80f),
                  )
                assertThat(layout.lines).isEqualTo(expectedLayout.lines)
              }
            },
          )
        }
      startLatch.countDown()
      futures.forEach { it.get(15, TimeUnit.SECONDS) }
    } finally {
      pool.shutdownNow()
    }
  }
}
