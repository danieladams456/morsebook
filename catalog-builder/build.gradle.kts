plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    implementation(project(":core"))
    testImplementation(libs.kotlin.test.junit)
    implementation("org.apache.commons:commons-csv:1.14.1")
}
