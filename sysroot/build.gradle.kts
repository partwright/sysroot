plugins {
    id("ink.partwright.android.build.jvm")
}

// The version a release tags (docs/releasing.md); consumers pin the tag, not this.
group = "ink.partwright"
version = "0.1.4"

dependencies {
    implementation(libs.commons.compress)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}
