package codes.ingram.rcli.conformance.corpus

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class JavaHttpUpstreamTransportTest {
  @Test
  fun buildRequest_githubAndNonGithubHosts_attachesBearerTokenOnlyToGitHubHosts() {
    val transport = JavaHttpUpstreamTransport(githubToken = "ghs_test_token")

    val apiReq =
      transport.buildRequest(
        "https://api.github.com/repos/androidx/androidx/contents/raw",
        "application/vnd.github+json",
      )
    assertThat(apiReq.headers().firstValue("Authorization").orElse(null))
      .isEqualTo("Bearer ghs_test_token")

    val rawReq =
      transport.buildRequest(
        "https://raw.githubusercontent.com/androidx/androidx/main/foo.rc",
        "application/octet-stream",
      )
    assertThat(rawReq.headers().firstValue("Authorization").orElse(null))
      .isEqualTo("Bearer ghs_test_token")

    // Negative control 1: non-GitHub hosts must never receive the GitHub bearer token.
    val externalReq =
      transport.buildRequest("https://example.com/foo.rc", "application/octet-stream")
    assertThat(externalReq.headers().firstValue("Authorization").isPresent).isFalse()

    // Negative control 2: lookalike/suffix host and plaintext HTTP on GitHub host omit token.
    val lookalikeReq =
      transport.buildRequest(
        "https://api.github.com.evil.com/repos/androidx/androidx/contents/raw",
        "application/vnd.github+json",
      )
    assertThat(lookalikeReq.headers().firstValue("Authorization").isPresent).isFalse()

    val httpReq =
      transport.buildRequest(
        "http://api.github.com/repos/androidx/androidx/contents/raw",
        "application/vnd.github+json",
      )
    assertThat(httpReq.headers().firstValue("Authorization").isPresent).isFalse()

    // Negative control 3: null or blank/whitespace token omits Authorization header.
    for (token in listOf(null, "", "   ")) {
      val unauthTransport = JavaHttpUpstreamTransport(githubToken = token)
      val unauthReq =
        unauthTransport.buildRequest(
          "https://api.github.com/repos/androidx/androidx/contents/raw",
          "application/vnd.github+json",
        )
      assertThat(unauthReq.headers().firstValue("Authorization").isPresent).isFalse()
    }
  }

  @Test
  fun downloadFile_transient429And503_retriesWithBackoffAndRetryAfterClamping() {
    val attempts = AtomicInteger(0)
    val sleeps = mutableListOf<Long>()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/fixture.rc") { exchange ->
      when (attempts.incrementAndGet()) {
        1 -> {
          exchange.responseHeaders.add("Retry-After", "999999")
          exchange.sendResponseHeaders(429, -1)
        }
        2 -> {
          exchange.responseHeaders.add("Retry-After", "-5")
          exchange.sendResponseHeaders(503, -1)
        }
        3 -> {
          exchange.responseHeaders.add("Retry-After", "abc")
          exchange.sendResponseHeaders(503, -1)
        }
        else -> {
          val payload = byteArrayOf(1, 2, 3, 4)
          exchange.sendResponseHeaders(200, payload.size.toLong())
          exchange.responseBody.use { it.write(payload) }
        }
      }
      exchange.close()
    }
    server.start()
    try {
      val transport =
        JavaHttpUpstreamTransport(
          githubToken = null,
          maxAttempts = 4,
          initialBackoffMs = 250L,
          sleeper = { sleeps.add(it) },
        )
      val url = "http://127.0.0.1:${server.address.port}/fixture.rc"
      val bytes = transport.downloadFile(url)
      assertThat(bytes).isEqualTo(byteArrayOf(1, 2, 3, 4))
      assertThat(attempts.get()).isEqualTo(4)
      // Attempt 1 clamped Retry-After to 10_000L; attempts 2-3 fell back to 500L and 1000L.
      assertThat(sleeps).containsExactly(10_000L, 500L, 1_000L).inOrder()
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun downloadFile_nonRetryable404AndExhausted429_failsFastOrAfterMaxAttempts() {
    val notFoundCalls = AtomicInteger(0)
    val rateLimitCalls = AtomicInteger(0)
    val sleeps = mutableListOf<Long>()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/missing.rc") { exchange ->
      notFoundCalls.incrementAndGet()
      exchange.sendResponseHeaders(404, -1)
      exchange.close()
    }
    server.createContext("/limited.rc") { exchange ->
      rateLimitCalls.incrementAndGet()
      exchange.sendResponseHeaders(429, -1)
      exchange.close()
    }
    server.start()
    try {
      val transport =
        JavaHttpUpstreamTransport(
          githubToken = null,
          maxAttempts = 3,
          initialBackoffMs = 100L,
          sleeper = { sleeps.add(it) },
        )
      val base = "http://127.0.0.1:${server.address.port}"

      // Negative control: 404 fails immediately on attempt 1 without sleeping or retrying.
      val notFoundErr = assertFailsWith<IOException> { transport.downloadFile("$base/missing.rc") }
      assertThat(notFoundErr.message).contains("HTTP 404")
      assertThat(notFoundCalls.get()).isEqualTo(1)
      assertThat(sleeps).isEmpty()

      // Exhausted 429 retries fail after maxAttempts with bounded exponential backoff.
      val rateLimitErr = assertFailsWith<IOException> { transport.downloadFile("$base/limited.rc") }
      assertThat(rateLimitErr.message).contains("HTTP 429")
      assertThat(rateLimitCalls.get()).isEqualTo(3)
      assertThat(sleeps).containsExactly(100L, 200L).inOrder()
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun constructor_invalidRetryConfig_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { JavaHttpUpstreamTransport(maxAttempts = 0) }
    assertFailsWith<IllegalArgumentException> { JavaHttpUpstreamTransport(initialBackoffMs = -1L) }
  }
}
