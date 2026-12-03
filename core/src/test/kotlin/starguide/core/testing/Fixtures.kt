package starguide.core.testing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

object Fixtures {
    val json = Json { ignoreUnknownKeys = true }

    fun text(name: String): String =
        requireNotNull(Fixtures::class.java.getResourceAsStream("/fixtures/$name")) { "нет фикстуры $name" }
            .bufferedReader().use { it.readText() }

    fun element(name: String): JsonElement = json.parseToJsonElement(text(name))
}
