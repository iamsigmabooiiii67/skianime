package com.skianime.app.data

import java.io.File

internal fun providerFixture(name: String): String {
    val root = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "source-server/test/fixtures").isDirectory }
        ?: error("Backend provider fixtures were not found")
    return File(root, "source-server/test/fixtures/$name").readText()
}
