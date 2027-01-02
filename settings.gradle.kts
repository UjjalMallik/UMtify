pluginManagement {
    buildscript {
        repositories {
            google()
            mavenCentral()
        }
        dependencies {
            classpath("com.android.tools:r8:8.13.25")
        }
    }
    repositories {
        google()
        // Maven Central itself rate-limits GitHub Actions runner IPs with HTTP
        // 429; this Google-run mirror of the same artifacts absorbs that load,
        // so resolution only falls through to mavenCentral() when it can't serve.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        // NewPipeExtractor / InnerTubeX are published via JitPack.
        // Content-filtered to the groups actually taken from there, so
        // JitPack can never serve (or shadow) any other dependency.
        maven("https://jitpack.io") {
            content {
                includeGroup("com.github.TeamNewPipe")
                includeGroup("com.github.MetrolistGroup.innertubex")
                includeGroup("com.github.MuntashirAkon")
                includeGroup("com.github.MuntashirAkon.spake2-java")
            }
        }
    }
}

rootProject.name = "UMtify"
include(":app")
include(":shared")
include(":sharedUi")
