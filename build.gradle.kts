plugins {
    kotlin("jvm") version "2.1.10" apply false
    `maven-publish`
}

allprojects {
    group = "ru.vpa.porting"
    version = rootProject.version
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}

subprojects {
    apply(plugin = "maven-publish")
    extensions.configure<PublishingExtension> {
        repositories {
            maven {
                name = "Validation"
                url = rootProject.layout.buildDirectory.dir("maven-repository").get().asFile.toURI()
            }
        }
    }
}
