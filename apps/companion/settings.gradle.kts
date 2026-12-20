pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositories {
        google(); mavenCentral()
        // Aman's Agent Tools SDK, attached to each AgentBridge release as an .aar.
        ivy("https://github.com/aman-dhakar-191/AgentBridge/releases/download/") {
            patternLayout { artifact("v[revision]/[artifact]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeGroup("aman-dhakar-191") }
        }
    }
}
rootProject.name = "ChronixCompanion"
include(":app")
