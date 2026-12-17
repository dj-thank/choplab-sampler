package com.choplab.jvm

import com.choplab.core.persistence.*
import com.choplab.core.model.Project
import java.io.ByteArrayInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.*
import java.util.UUID

data class Recovery(val project: Project, val revision: Long, val generation: Long)

/**
 * Exactly three atomic document slots. A slot contains its revision and hash in the same commit.
 * Required assets are flushed, hash/format checked and published before any document references them.
 * No destructive asset GC: callers can inspect protection roots, including Undo and active jobs.
 */
class AutosaveStore(directory: Path, private val assets: FileAssetStore, private val beforeDocumentCommit: () -> Unit = {}) {
    val directory: Path
    private val lock: StoreLock
    private data class Baseline(val newest: Recovery?, val revision: Long?)
    private var baseline: Baseline? = null
    init {
        Files.createDirectories(directory); require(!Files.isSymbolicLink(directory))
        this.directory = directory.toRealPath(); lock = StoreLocks.forPath(this.directory)
    }
    fun save(project: Project, revision: Long, newAssets: Map<String, ByteArray> = emptyMap()): Boolean =
        commit(project, revision, newAssets, requireCurrent = false)

    /** A close or recording acknowledgement must never mistake a skipped, conflicting write for success. */
    internal fun ensureSaved(project: Project, revision: Long) {
        commit(project, revision, emptyMap(), requireCurrent = true)
    }

    private fun commit(project: Project, revision: Long, newAssets: Map<String, ByteArray>,
        requireCurrent: Boolean): Boolean = synchronized(lock) {
        require(revision >= 0)
        check(!lock.saving) { "Recursive autosave" }
        lock.saving = true
        try {
            withStoreFileLock(directory.resolve(LOCK_NAME), ifBusy = {
                throw IOException("Another process is saving this document")
            }) { commitLocked(project, revision, newAssets, requireCurrent) }
        } finally { lock.saving = false }
    }

    private fun commitLocked(project: Project, revision: Long, newAssets: Map<String, ByteArray>,
        requireCurrent: Boolean): Boolean {
        val byIndex = readSlots()
        val slots = byIndex.filterNotNull()
        val newest = slots.maxByOrNull { it.generation }
        val highest = newest?.generation ?: -1L
        // Revisions only order edits inside one recovered session. A different writer can
        // legitimately publish revision 3 after recovering 2 while revision 100 is offline.
        val opened = baseline
        // A slot lost to corruption can be reused with the same generation and revision.
        val changed = opened != null && opened.newest != newest
        val initial = if (opened == null) latestValid(slots) else null
        val lastRevision = opened?.revision ?: initial?.revision
        if (changed || (lastRevision != null && revision <= lastRevision)) {
            if (requireCurrent) {
                val current = initial ?: latestValid(slots)
                check(current != null && current.revision == revision && current.project == project &&
                    (if (changed) current.generation == highest else revision == lastRevision)) {
                    "A different document is already saved in this profile"
                }
                if (changed) baseline = Baseline(newest, revision)
            }
            return false
        }
        require(newAssets.keys.all { hash -> project.assets.any { it.hash == hash } })
        newAssets.forEach { (hash, bytes) -> assets.publish(project.asset(hash), ByteArrayInputStream(bytes)) }
        require(project.assets.all { !it.required || assets.verified(it) }) { "Autosave cannot commit missing assets" }
        // Document generations remain monotonic even if their audio is temporarily offline.
        check(highest < Long.MAX_VALUE)
        val generation = highest + 1
        val document = ProjectJson.encode(project)
        val envelope = ProjectJson.encodeElement(obj("generation" to num(generation), "revision" to num(revision), "documentHash" to str(sha256(document)), "project" to ProjectJson.toJson(project)))
        val pending = directory.resolve(".document-${UUID.randomUUID()}.pending")
        try {
            FileOutputStream(pending.toFile()).use { output -> output.write(envelope); output.fd.sync() }
            require(readDocument(pending)?.let {
                it.project == project && it.revision == revision && it.generation == generation && hasRequiredAssets(it)
            } == true)
            beforeDocumentCommit()
            val index = (generation % 3).toInt()
            val target = directory.resolve("autosave.$index.json")
            if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
                require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
                val previous = byIndex[index]
                if (previous == null || missingAudioOnRotation(previous, project)) {
                    // Preserve the exact envelope when its audio is offline, even across app restarts.
                    // A newer format or damaged document may also be recoverable.
                    check(readDocument(target) == previous) { "Autosave changed during recovery" }
                    Files.move(target, directory.resolve("retained-unreadable-${UUID.randomUUID()}.json"),
                        StandardCopyOption.ATOMIC_MOVE)
                }
            }
            Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            baseline = Baseline(Recovery(project, revision, generation), revision)
            return true
        } finally { Files.deleteIfExists(pending) }
    }
    fun recover(): Recovery? = synchronized(lock) {
        val slots = documents()
        val recovered = latestValid(slots)
        baseline = Baseline(slots.maxByOrNull { it.generation }, recovered?.revision)
        recovered
    }
    fun protectedAssets(undoRedo: Set<String> = emptySet(), activeJobs: Set<String> = emptySet()): Set<String> = synchronized(lock) {
        (documents().filter(::hasRequiredAssets).flatMap { g -> g.project.assets.map { it.hash } } + undoRedo + activeJobs).toSet()
    }
    // Read the small documents first. Only protection roots and fallbacks need older audio.
    private fun readSlots() = (0..2).map { readDocument(directory.resolve("autosave.$it.json")) }
    private fun documents() = readSlots().filterNotNull()
    private fun latestValid(slots: List<Recovery>) =
        slots.sortedByDescending { it.generation }.firstOrNull(::hasRequiredAssets)
    private fun hasRequiredAssets(candidate: Recovery): Boolean = try {
        candidate.project.assets.all { !it.required || assets.verified(it) }
    } catch (_: Exception) { false }

    // The pending document's required assets were just verified. Only inspect audio
    // unique to the outgoing slot, never decode the other two generations on a write.
    private fun missingAudioOnRotation(previous: Recovery, verified: Project): Boolean {
        val outgoing = previous.project.assets
        if (outgoing == verified.assets) return false
        val checked = verified.assets.filter { it.required }.toHashSet()
        return try {
            outgoing.any { it.required && it !in checked && !assets.verified(it) }
        } catch (_: Exception) { true }
    }

    internal companion object {
        const val LOCK_NAME = ".autosave-v1.lock"
    }

    private fun readDocument(path: Path): Recovery? {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        return try {
            require(Files.size(path) <= ProjectJson.MAX_BYTES)
            val root = Files.newInputStream(path).use { ProjectJson.parse(readBounded(it, ProjectJson.MAX_BYTES.toLong())).obj() }
                .fields("generation", "revision", "documentHash", "project")
            val generation = root.long("generation"); val revision = root.long("revision")
            require(generation >= 0 && revision >= 0)
            // Verify the stored document before materializing defaults added by a later reader.
            // Re-encoding the upgraded model would falsely corrupt an older schema10 envelope.
            val document = root.getValue("project").obj()
            require(sha256(ProjectJson.encodeElement(document)) == root.string("documentHash"))
            Recovery(ProjectJson.fromJson(document), revision, generation)
        } catch (_: Exception) { null }
    }
}
