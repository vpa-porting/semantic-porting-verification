plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin { jvmToolchain(17) }

java { withSourcesJar() }

repositories {
    ivy {
        name = "DaikonDistribution"
        url = uri("https://plse.cs.washington.edu/daikon/download/")
        patternLayout { artifact("daikon-[revision].[ext]") }
        metadataSources { artifact() }
        content { includeModule("daikon.distribution", "daikon") }
    }
}

val daikon by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("com.github.vpa-research:libsl-parser:c2db6b6")
    testImplementation(kotlin("test"))
    add(daikon.name, "daikon.distribution:daikon:5.9.2@zip")
}

val daikonJar =
    providers
        .gradleProperty("daikonJar")
        .map(::file)
        .orElse(
            providers.provider {
                zipTree(daikon.singleFile).matching { include("*/daikon.jar") }.singleFile
            }
        )

tasks.test {
    useJUnitPlatform()
    inputs.file(daikonJar)
    doFirst { systemProperty("daikonJar", daikonJar.get().absolutePath) }
}

publishing { publications { create<MavenPublication>("library") { from(components["java"]) } } }
