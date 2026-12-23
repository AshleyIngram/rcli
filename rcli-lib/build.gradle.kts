plugins { alias(libs.plugins.kotlin.serialization) }

kotlin { explicitApi() }

dependencies {
  api(project(":rcli-core"))
  api(project(":rcli-ansi"))
  implementation(libs.kotlinx.serialization.json)

  testImplementation(libs.androidx.remote.creation.core)
  testImplementation(libs.kotlinx.coroutines.test)
}
