pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        google()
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
