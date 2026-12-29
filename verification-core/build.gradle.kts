plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin { jvmToolchain(17) }

java { withSourcesJar() }

dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.github.vpa-research:libsl-parser:c2db6b6")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    providers.gradleProperty("daikonJar").orNull?.let { systemProperty("daikonJar", it) }
}

publishing { publications { create<MavenPublication>("library") { from(components["java"]) } } }
