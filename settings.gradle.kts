pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "LiBurn"
include(":app")
// The shared core (card 7094e5d1 point 4): USB mass storage + SCSI-MMC, also used by LiDio Android (3ea010a2).
include(":kern")
