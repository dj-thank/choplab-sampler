package com.choplab.apple

import com.choplab.core.model.Project
import com.choplab.core.persistence.*

internal data class Recovery(val project: Project, val revision: Long, val generation: Long)

/**
 * Exactly three atomic document slots, with the JVM hosts' envelope: a slot holds its generation, revision and the
 * document's hash in one file, written to a synced pending file and renamed into place. Required assets must already
 * be verified in the store; a slot that fails any check is ignored, so recovery falls back to an older one.
 */
internal class IosAutosave(directory: String, private val assets: IosAssetStore,
    private val beforeCommit: () -> Unit = {}) {
    val directory = canonicalDirectory(directory)
    // Editors in the same app can briefly share a profile while a window is reopening.
    private companion object { val lock = HostLock() }
    private data class Baseline(val newest: Recovery?, val recovered: Recovery?)
    private var baseline: Baseline? = null
    init { ensureDirectory(directory) }

    /** False means this exact document/revision is already durable, never that a newer unreadable slot won. */
    fun save(project: Project, revision: Long): Boolean = lock.withLock {
        require(revision >= 0)
        val slots = documents()
        val newest = slots.maxByOrNull { it.generation }
        val highest = newest?.generation ?: -1L
        val opened = baseline ?: Baseline(newest, latestValid(slots)).also { baseline = it }
        // An unreadable slot can be replaced with different music at the same generation.
        check(newest == opened.newest) { "Another editor saved this document" }
        opened.recovered?.let { previous ->
            require(revision >= previous.revision) { "Stale autosave revision" }
            if (revision == previous.revision) {
                require(project == previous.project) { "Conflicting autosave revision" }
                if (latestValid(slots) == previous) return@withLock false
                check(previous.generation == highest) { "A newer document became available" }
            }
        }
        // A temporarily unavailable asset must not reset the generation counter and make an older slot win later.
        require(project.assets.all { !it.required || assets.verified(it) }) { "Autosave cannot commit missing assets" }
        check(highest < Long.MAX_VALUE)
        val generation = highest + 1
        val document = ProjectJson.encode(project)
        val envelope = ProjectJson.encodeElement(obj("generation" to num(generation), "revision" to num(revision),
            "documentHash" to str(sha256(document)), "project" to ProjectJson.toJson(project)))
        val pending = "$directory/." + uniqueName("document-") + ".pending"
        try {
            requireDiskSpace(directory, envelope.size.toLong())
            FileWriter(pending, maxBytes = ProjectJson.MAX_BYTES.toLong()).use { writer -> writer.write(envelope); writer.syncAndClose() }
            require(readGeneration(pending)?.let { it.project == project && it.revision == revision && it.generation == generation } == true)
            beforeCommit()
            val destination = "$directory/autosave.${generation % 3}.json"
            // A broken generation is evidence, not expendable history. Keep it outside the rotating slots.
            if (regularFileSize(destination) != null && readGeneration(destination) == null)
                renameReplacing(destination, "$directory/" + uniqueName("retained-unreadable-") + ".json")
            renameReplacing(pending, destination)
            val saved = Recovery(project, revision, generation)
            baseline = Baseline(saved, saved)
            true
        } finally { deleteFile(pending) }
    }

    fun recover(): Recovery? = lock.withLock {
        val slots = documents()
        latestValid(slots).also { baseline = Baseline(slots.maxByOrNull { slot -> slot.generation }, it) }
    }

    fun contains(project: Project, revision: Long): Boolean = lock.withLock {
        val slots = documents()
        val latest = latestValid(slots)
        latest?.revision == revision && latest.project == project &&
            slots.maxByOrNull { it.generation } == baseline?.newest
    }

    /** Whether any slot file exists, valid or not; a failed recovery must then not start over silently. */
    fun hasSavedDocument(): Boolean = (0..2).any { regularFileSize("$directory/autosave.$it.json") != null }

    private fun documents() = (0..2).mapNotNull { readGeneration("$directory/autosave.$it.json", verifyAssets = false) }

    private fun latestValid(slots: List<Recovery>): Recovery? =
        slots.sortedByDescending { it.generation }.firstOrNull(::hasAssets)

    private fun hasAssets(slot: Recovery): Boolean = try {
        slot.project.assets.all { !it.required || assets.verified(it) }
    } catch (_: Exception) { false }

    private fun readGeneration(path: String, verifyAssets: Boolean = true): Recovery? = try {
        val root = ProjectJson.parse(readFile(path, ProjectJson.MAX_BYTES.toLong())).obj()
            .fields("generation", "revision", "documentHash", "project")
        val generation = root.long("generation"); val revision = root.long("revision")
        require(generation >= 0 && revision >= 0)
        // Verify the stored document before materializing defaults added by a later reader.
        val document = root.getValue("project").obj()
        require(sha256(ProjectJson.encodeElement(document)) == root.string("documentHash"))
        val project = ProjectJson.fromJson(document)
        if (verifyAssets) require(project.assets.all { !it.required || assets.verified(it) })
        Recovery(project, revision, generation)
    } catch (_: Exception) { null }
}
