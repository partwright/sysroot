pluginManagement {
    // A local android-build checkout replaces its released plugins (android-build's docs/design.md).
    providers.gradleProperty("ink.partwright.android.build.dir").orNull?.let { includeBuild(it) }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "sysroot-build"

// An app takes it by includeBuild: ink.partwright:sysroot resolves to this project (docs/consuming.md).
include(":sysroot")
