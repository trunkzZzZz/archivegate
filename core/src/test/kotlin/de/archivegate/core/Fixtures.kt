package de.archivegate.core

object Fixtures {
    fun read(name: String): String =
        requireNotNull(javaClass.classLoader.getResource(name)) { "Fixture $name fehlt" }.readText()
}
