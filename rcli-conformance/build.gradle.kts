plugins {
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
}

val skikoRuntimeCoordinate: String by rootProject.extra

dependencies {
  implementation(project(":rcli-core"))
  implementation(project(":rcli-ansi"))
  implementation(project(":rcli-kitty"))
  implementation(project(":rcli-tty"))
  implementation(project(":rcli-lib"))
  implementation(libs.androidx.remote.creation.core)
  implementation(libs.androidx.remote.creation.compose)
  implementation(libs.androidx.remote.generator)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.skiko.awt)
  runtimeOnly(skikoRuntimeCoordinate)

  testImplementation(libs.kotlinx.coroutines.test)
}

val conformanceGitSha: String =
  providers
    .gradleProperty("conformanceGitSha")
    .orElse(providers.environmentVariable("GITHUB_SHA"))
    .orElse("local")
    .get()

val conformanceReportDir = layout.buildDirectory.dir("reports/conformance")
val conformanceSiteDir = layout.buildDirectory.dir("reports/conformance-site")

tasks.register<JavaExec>("generateConformanceReport") {
  group = "verification"
  description = "Generates conformance-report.json, CONFORMANCE_MATRIX.md, and preview screenshots."
  classpath = sourceSets.main.get().runtimeClasspath
  mainClass.set("dev.rcli.conformance.report.ConformanceMainKt")
  args("report", conformanceReportDir.get().asFile.absolutePath, conformanceGitSha)
}

tasks.register<JavaExec>("diffConformanceReport") {
  group = "verification"
  description = "Diffs the generated conformance report against a baseline conformance-report.json."
  dependsOn("generateConformanceReport")
  classpath = sourceSets.main.get().runtimeClasspath
  mainClass.set("dev.rcli.conformance.report.ConformanceMainKt")
  val baselinePath = providers.gradleProperty("baseline").orElse("").get()
  val currentJson = conformanceReportDir.get().file("conformance-report.json").asFile.absolutePath
  val diffMd = conformanceReportDir.get().file("conformance-diff.md").asFile.absolutePath
  args("diff", baselinePath, currentJson, diffMd)
}

tasks.register<JavaExec>("generateConformanceSite") {
  group = "verification"
  description = "Generates the static HTML GitHub Pages conformance dashboard."
  classpath = sourceSets.main.get().runtimeClasspath
  mainClass.set("dev.rcli.conformance.report.ConformanceMainKt")
  args("site", conformanceSiteDir.get().asFile.absolutePath, conformanceGitSha)
}
