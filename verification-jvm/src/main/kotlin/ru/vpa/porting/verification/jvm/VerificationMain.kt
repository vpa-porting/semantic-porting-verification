package ru.vpa.porting.verification.jvm

import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import ru.vpa.porting.verification.*

/** Gradle-independent entry point; adapters may call any language or external test framework. */
object VerificationMain {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 1) { "Usage: VerificationMain <configuration.json>" }
        val json = JsonParser.parseString(Files.readString(Path.of(args[0]))).asJsonObject
        fun string(name: String) = json[name]?.takeUnless { it.isJsonNull }?.asString
        val options = VerificationOptions(
            sourceSpecification = requireNotNull(string("sourceSpecification")),
            outputDirectory = requireNotNull(string("outputDirectory")),
            adapterClass = requireNotNull(string("adapterClass")), mode = string("mode") ?: "infer",
            daikonJar = string("daikonJar"), replayDirectory = string("replayDirectory"),
            suppliedSpecification = string("suppliedSpecification"), candidateSpecification = string("candidateSpecification"),
            seed = json["seed"]?.asLong ?: 1927, cases = json["cases"]?.asInt ?: 200,
            repair = json["repair"]?.asBoolean ?: true, coverage = json["coverage"]?.asBoolean ?: true,
            framework = string("framework") ?: "direct", testMethod = string("testMethod") ?: "differential")
        val type = Class.forName(options.adapterClass)
        require(VerificationAdapter::class.java.isAssignableFrom(type)) { "Adapter must implement VerificationAdapter" }
        val adapter = type.getConstructor(VerificationOptions::class.java).newInstance(options) as VerificationAdapter
        VerificationSession(adapter, options).run()
    }
}
