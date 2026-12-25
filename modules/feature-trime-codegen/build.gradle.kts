plugins {
    id("org.autojs.build.versions")
    id("org.jetbrains.kotlin.jvm")
}
dependencies {
    implementation("com.squareup:kotlinpoet-ksp:2.2.0")
    implementation("com.google.devtools.ksp:symbol-processing-api:2.3.6")
}
