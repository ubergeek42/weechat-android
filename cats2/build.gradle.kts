plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.android.library) apply false
    id("common")
}

subprojects {
    group = "cats"
    version = "unspecified"
}
