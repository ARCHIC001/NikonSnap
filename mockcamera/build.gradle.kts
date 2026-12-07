plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":ptpip"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.core)
}

tasks.register<JavaExec>("runDemo") {
    group = "application"
    description = "Starts a standalone Mock Nikon Z-series PTP/IP responder (default z8 on port 15740)"
    mainClass.set("dev.nikonsnap.mockcamera.MockCameraDemoMainKt")
    classpath = sourceSets["main"].runtimeClasspath
    jvmArgs("-Djava.awt.headless=true")
    val demoArgs = mutableListOf<String>()
    providers.gradleProperty("mockPort").orNull?.let { demoArgs += "--port=$it" }
    providers.gradleProperty("mockModel").orNull?.let { demoArgs += "--model=$it" }
    if (demoArgs.isNotEmpty()) {
        args(demoArgs)
    }
}
