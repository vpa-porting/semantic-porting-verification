plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.8.0"
}

rootProject.name = "semantic-porting-verification"

include("verification-core", "verification-jvm", "verification-gradle-plugin")
