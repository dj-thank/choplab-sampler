package com.choplab.desktop.next

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.*

internal class NextProfileInUse : IOException("An editor already owns this profile")

/**
 * Own the entire recording and recovery session, including scanning unfinished takes at launch.
 * The stable empty file stays on disk. Closing its channel or process releases the OS lock.
 */
internal class NextProfileLease private constructor(
    private val root: Path,
    private val channel: FileChannel,
) : AutoCloseable {
    override fun close() {
        synchronized(owners) {
            if (owners[root] !== this) return
            channel.close()
            owners.remove(root)
        }
    }

    companion object {
        internal const val FILE_NAME = ".next-session-v1.lock"
        // Avoid a second open even in one JVM: on POSIX, closing it may release the first lock.
        private val owners = mutableMapOf<Path, NextProfileLease>()

        fun acquire(directory: Path): NextProfileLease {
            Files.createDirectories(directory)
            require(!Files.isSymbolicLink(directory)) { "Profile directory must not be a symbolic link" }
            val root = directory.toRealPath()
            return synchronized(owners) {
                if (root in owners) throw NextProfileInUse()
                val path = root.resolve(FILE_NAME)
                val channel = FileChannel.open(path, CREATE, READ, WRITE, NOFOLLOW_LINKS)
                try {
                    if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || channel.size() != 0L)
                        throw IOException("Invalid editor lock file")
                    val lock = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                    if (lock == null) throw NextProfileInUse()
                    NextProfileLease(root, channel).also { owners[root] = it }
                } catch (failure: Throwable) {
                    try { channel.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
                    throw failure
                }
            }
        }
    }
}
