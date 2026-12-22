kotlin { explicitApi() }

dependencies {
  api(libs.androidx.remote.core)
  api(libs.kotlinx.coroutines.core)

  testImplementation(libs.kotlinx.coroutines.test)
}
