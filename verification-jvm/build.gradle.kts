plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin {
    jvmToolchain(17)
    compilerOptions.freeCompilerArgs.add("-Xjvm-default=all")
}

java { withSourcesJar() }

dependencies {
    api(project(":verification-core"))
    implementation("org.jacoco:org.jacoco.core:0.8.13")
    implementation("com.code-intelligence:jazzer:0.30.0")
    implementation("com.code-intelligence:jazzer-api:0.30.0")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }

publishing { publications { create<MavenPublication>("library") { from(components["java"]) } } }
