package ru.vpa.porting.verification.jvm

import java.nio.file.Files
import java.nio.file.Path

/** Recreate distinct regular files for each side; inputs never contain real filesystem paths. */
internal object JvmFiles {
    fun prepare(directory: Path, name: String, value: Any?): Path? {
        if (value == null) return null
        require(name.matches(Regex("[A-Za-z_$][A-Za-z0-9_$]*")))
        val state = value as Map<*, *>
        val file = Files.createDirectories(directory).resolve(name)
        Files.deleteIfExists(file)
        if (state["exists"] == true) {
            val bytes = (state["bytes"] as List<*>).map { (it as Number).toByte() }.toByteArray()
            Files.write(file, bytes)
        }
        return file
    }

    fun bytes(value: Any?): List<Byte>? =
        (value as? Path)?.takeIf { Files.exists(it) }?.let { Files.readAllBytes(it).toList() }
}
