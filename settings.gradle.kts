// Google's copy of Maven Central comes first in both lists, because Maven Central often refuses GitHub Actions with "too many requests".
pluginManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        // sherpa-onnx is only published as a file on its GitHub releases.
        ivy("https://github.com") {
            patternLayout { artifact("[organisation]/[module]/releases/download/v[revision]/[module]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeGroup("k2-fsa") }
        }
    }
}
rootProject.name = "recorder"
include(":app")
