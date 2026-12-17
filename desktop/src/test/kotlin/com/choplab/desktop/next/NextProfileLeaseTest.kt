package com.choplab.desktop.next

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.*

class NextProfileLeaseTest {
    @Test fun anotherProcessIsExcludedUntilTheOwnerExitsEvenAfterACrash() {
        val root = Files.createTempDirectory("next owner ")
        val log = root.resolve("child.log")
        try {
            val paths = listOf(NextLeaseProcess::class.java, NextProfileLease::class.java, Unit::class.java)
                .map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString() }.distinct()
            val executable = if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java"
            val child = ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-cp", paths.joinToString(File.pathSeparator), NextLeaseProcess::class.java.name, root.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start()
            try {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                while (!Files.exists(root.resolve("ready")) && child.isAlive && System.nanoTime() < deadline) Thread.sleep(10)
                assertTrue(Files.exists(root.resolve("ready")) && child.isAlive, Files.readString(log))
                assertFailsWith<NextProfileInUse> { NextProfileLease.acquire(root).close() }
            } finally {
                child.destroyForcibly()
                assertTrue(child.waitFor(10, TimeUnit.SECONDS))
            }
            // Windows can signal process exit just before the OS releases its file handles.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                try { NextProfileLease.acquire(root).close(); break }
                catch (busy: NextProfileInUse) {
                    if (System.nanoTime() >= deadline) throw busy
                    Thread.sleep(10)
                }
            }
            assertEquals(0L, Files.size(root.resolve(NextProfileLease.FILE_NAME)))
        } finally { root.toFile().deleteRecursively() }
    }
}

internal object NextLeaseProcess {
    @JvmStatic fun main(arguments: Array<String>) {
        val root = Path.of(arguments.single())
        NextProfileLease.acquire(root).use {
            Files.createFile(root.resolve("ready"))
            System.`in`.read()
        }
    }
}
