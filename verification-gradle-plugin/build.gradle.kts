plugins {
    kotlin("jvm")
    `java-gradle-plugin`
    `maven-publish`
}

kotlin { jvmToolchain(17) }

java { withSourcesJar() }

dependencies {
    implementation(project(":verification-jvm"))
    testImplementation(kotlin("test"))
    testImplementation(gradleTestKit())
}

gradlePlugin {
    plugins {
        create("verification") {
            id = "ru.vpa.porting.verification"
            implementationClass = "ru.vpa.porting.verification.gradle.VerificationPlugin"
            displayName = "Semantic porting verification"
            description =
                "Runs differential verification, Daikon inference and LibSL refinement with configured adapters."
        }
    }
}

tasks.jar { manifest.attributes["Implementation-Version"] = project.version }

tasks.test {
    useJUnitPlatform()
    dependsOn(
        ":verification-core:publishAllPublicationsToValidationRepository",
        ":verification-jvm:publishAllPublicationsToValidationRepository",
        "publishAllPublicationsToValidationRepository",
    )
    systemProperty(
        "verification.testRepository",
        rootProject.layout.buildDirectory.dir("maven-repository").get().asFile.toURI(),
    )
    systemProperty("verification.testGradleHome", gradle.gradleUserHomeDir.absolutePath)
    systemProperty("verification.testVersion", project.version)
}
