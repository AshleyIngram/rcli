import org.gradle.process.CommandLineArgumentProvider

plugins {
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
}

val skikoRuntimeCoordinate: String by rootProject.extra

val cmpRefRuntime by configurations.creating {
  isCanBeConsumed = false
  isCanBeResolved = true
}

dependencies {
  implementation(project(":rcli-core"))
  implementation(project(":rcli-ansi"))
  implementation(project(":rcli-kitty"))
  implementation(project(":rcli-tty"))
  implementation(project(":rcli-lib"))
  implementation(project(":rcli-demos"))
  implementation(libs.androidx.remote.creation.core)
  implementation(libs.androidx.remote.creation.compose)
  implementation(libs.androidx.remote.generator)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.skiko.awt)
  runtimeOnly(skikoRuntimeCoordinate)
  cmpRefRuntime(project(":rcli-conformance-ref"))

  testImplementation(libs.kotlinx.coroutines.test)
}

val generatedResourcesDir = layout.buildDirectory.dir("generated/resources/rcli-conformance")
val remoteComposeVersionProvider = libs.versions.androidx.remote

val generateConformanceMetadata =
  tasks.register("generateConformanceMetadata") {
    inputs.property("remoteComposeVersion", remoteComposeVersionProvider)
    outputs.dir(generatedResourcesDir)
    doLast {
      val outDir = generatedResourcesDir.get().asFile
      outDir.mkdirs()
      outDir
        .resolve("rcli-conformance.properties")
        .writeText("remoteComposeVersion=${remoteComposeVersionProvider.get()}\n")
    }
  }

sourceSets.named("main") { resources.srcDir(generateConformanceMetadata) }

val fullCorpusProvider = providers.gradleProperty("fullCorpus").orElse("false")
val upstreamCorpusCommitProvider = providers.gradleProperty("upstreamCorpusCommit").orElse("")
val upstreamCorpusDir = layout.buildDirectory.dir("upstream-corpus")

tasks.withType<Test>().configureEach {
  inputs.files(cmpRefRuntime)
  jvmArgumentProviders.add(
    CommandLineArgumentProvider {
      listOf(
        "-Drcli.expectedRemoteComposeVersion=${remoteComposeVersionProvider.get()}",
        "-Drcli.fullCorpus=${fullCorpusProvider.get()}",
        "-Drcli.upstreamCorpusDir=${upstreamCorpusDir.get().asFile.absolutePath}",
        "-Drcli.cmpRefClasspath=${cmpRefRuntime.asPath}",
      )
    },
  )
}

val fetchUpstreamCorpus =
  tasks.register<JavaExec>("fetchUpstreamCorpus") {
    group = "verification"
    description =
      "Fetches pinned AndroidX player-view-demos/res/raw/*.rc fixtures into build/upstream-corpus/ with SHA-256 verification."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("codes.ingram.rcli.conformance.corpus.UpstreamCorpusFetcherKt")
    outputs.dir(upstreamCorpusDir)
    argumentProviders.add(
      CommandLineArgumentProvider {
        val commit = upstreamCorpusCommitProvider.get()
        if (commit.isBlank()) listOf(upstreamCorpusDir.get().asFile.absolutePath)
        else listOf(upstreamCorpusDir.get().asFile.absolutePath, commit)
      },
    )
  }

val conformanceGitShaProvider =
  providers
    .gradleProperty("conformanceGitSha")
    .orElse(providers.environmentVariable("GITHUB_SHA"))
    .orElse("local")

val conformanceBaselineProvider = providers.gradleProperty("baseline").orElse("")
val conformanceReportDir = layout.buildDirectory.dir("reports/conformance")
val conformanceSiteDir = layout.buildDirectory.dir("reports/conformance-site")

val generateConformanceReport =
  tasks.register<JavaExec>("generateConformanceReport") {
    group = "verification"
    description =
      "Generates conformance-report.json, CONFORMANCE_MATRIX.md, and preview screenshots."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("codes.ingram.rcli.conformance.report.ConformanceMainKt")
    inputs.property("gitSha", conformanceGitShaProvider)
    inputs.property("remoteComposeVersion", remoteComposeVersionProvider)
    outputs.file(conformanceReportDir.map { it.file("conformance-report.json") })
    outputs.file(conformanceReportDir.map { it.file("CONFORMANCE_MATRIX.md") })
    outputs.dir(conformanceReportDir.map { it.dir("screenshots") })
    argumentProviders.add(
      CommandLineArgumentProvider {
        listOf(
          "report",
          conformanceReportDir.get().asFile.absolutePath,
          conformanceGitShaProvider.get(),
        )
      },
    )
  }

tasks.register<JavaExec>("diffConformanceReport") {
  group = "verification"
  description = "Diffs the generated conformance report against a baseline conformance-report.json."
  dependsOn(generateConformanceReport)
  classpath = sourceSets.main.get().runtimeClasspath
  mainClass.set("codes.ingram.rcli.conformance.report.ConformanceMainKt")
  val currentJsonFile = conformanceReportDir.map { it.file("conformance-report.json") }
  val diffMdFile = conformanceReportDir.map { it.file("conformance-diff.md") }
  inputs.file(currentJsonFile)
  inputs.property("baselinePath", conformanceBaselineProvider)
  inputs
    .files(
      conformanceBaselineProvider.map { path ->
        if (path.isBlank()) emptyList() else listOf(file(path))
      },
    )
    .optional()
  outputs.file(diffMdFile)
  argumentProviders.add(
    CommandLineArgumentProvider {
      listOf(
        "diff",
        conformanceBaselineProvider.get(),
        currentJsonFile.get().asFile.absolutePath,
        diffMdFile.get().asFile.absolutePath,
      )
    },
  )
}

val demoPreviewsDir = layout.buildDirectory.dir("reports/demo-previews")

tasks.register<JavaExec>("renderDemoPreviews") {
  group = "verification"
  description = "Renders the Standard ANSI output of every demo to <demo id>.png."
  classpath = sourceSets.main.get().runtimeClasspath
  mainClass.set("codes.ingram.rcli.conformance.report.ConformanceMainKt")
  outputs.dir(demoPreviewsDir)
  argumentProviders.add(
    CommandLineArgumentProvider { listOf("demos", demoPreviewsDir.get().asFile.absolutePath) },
  )
}

val corpusGalleryDir = layout.buildDirectory.dir("reports/corpus-gallery")
val corpusGalleryBackLinkProvider = providers.gradleProperty("corpusGalleryBackLink").orElse("")

tasks.register<JavaExec>("generateConformanceSite") {
  group = "verification"
  description = "Generates the static HTML GitHub Pages conformance dashboard."
  classpath = sourceSets.main.get().runtimeClasspath
  mainClass.set("codes.ingram.rcli.conformance.report.ConformanceMainKt")
  inputs.property("gitSha", conformanceGitShaProvider)
  inputs.property("remoteComposeVersion", remoteComposeVersionProvider)
  outputs.dir(conformanceSiteDir)
  argumentProviders.add(
    CommandLineArgumentProvider {
      listOf(
        "site",
        conformanceSiteDir.get().asFile.absolutePath,
        conformanceGitShaProvider.get(),
      )
    },
  )
}

tasks.register<JavaExec>("generateCorpusGallery") {
  group = "verification"
  description =
    "Renders every curated (or fetched upstream with -PfullCorpus=true) .rc fixture " +
      "side-by-side across CMP Reference, Kitty Hybrid, Standard ANSI, and 3-panel diff PNGs."
  mustRunAfter(fetchUpstreamCorpus)
  classpath = sourceSets.main.get().runtimeClasspath
  mainClass.set("codes.ingram.rcli.conformance.report.ConformanceMainKt")
  inputs.property("fullCorpus", fullCorpusProvider)
  inputs.property("corpusGalleryBackLink", corpusGalleryBackLinkProvider)
  inputs.property("remoteComposeVersion", remoteComposeVersionProvider)
  inputs.files(cmpRefRuntime)
  inputs
    .files(
      fullCorpusProvider.map { enabled ->
        if (enabled.equals("true", ignoreCase = true)) listOf(upstreamCorpusDir) else emptyList()
      },
    )
    .optional()
  outputs.dir(corpusGalleryDir)
  jvmArgumentProviders.add(
    CommandLineArgumentProvider { listOf("-Drcli.cmpRefClasspath=${cmpRefRuntime.asPath}") },
  )
  argumentProviders.add(
    CommandLineArgumentProvider {
      listOf(
        "gallery",
        corpusGalleryDir.get().asFile.absolutePath,
        fullCorpusProvider.get(),
        upstreamCorpusDir.get().asFile.absolutePath,
        corpusGalleryBackLinkProvider.get(),
      )
    },
  )
}
