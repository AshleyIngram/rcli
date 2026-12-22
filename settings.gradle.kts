pluginManagement {
  repositories {
    gradlePluginPortal()
    google()
    maven("https://maven-central.storage-download.googleapis.com/maven2/")
    mavenCentral()
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    maven("https://maven-central.storage-download.googleapis.com/maven2/")
    mavenCentral()
  }
}

rootProject.name = "rcli"

include(
  ":rcli-core",
  ":rcli-ansi",
  ":rcli-kitty",
  ":rcli-tty",
  ":rcli-lib",
  ":rcli-app",
  ":rcli-conformance",
)
