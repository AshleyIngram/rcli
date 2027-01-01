plugins { alias(libs.plugins.kotlin.compose) }

val skikoRuntimeClassifier: String by rootProject.extra

dependencies {
  implementation(libs.rc.player.compose)
  implementation(libs.rc.player.protocol)
  implementation(libs.rc.player.runtime)
  runtimeOnly(
    "org.jetbrains.skiko:skiko-awt-runtime-$skikoRuntimeClassifier:${libs.versions.cmp.skiko.get()}",
  )
}

tasks.named<org.gradle.language.jvm.tasks.ProcessResources>("processResources") {
  from(rootProject.file("rcli-conformance/src/main/resources/fonts")) {
    include("DejaVuSansMono.ttf", "DejaVuSansMono-Bold.ttf")
    into("fonts")
  }
}
