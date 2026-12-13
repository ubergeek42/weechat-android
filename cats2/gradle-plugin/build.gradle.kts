plugins {
    `java-gradle-plugin`
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    compileOnly(libs.kotlin.gradleplugin)
}

gradlePlugin {
    plugins {
        register("cats") {
            id = "cats"
            implementationClass = "cats.CatsCompilerPlugin"
        }
    }
}
