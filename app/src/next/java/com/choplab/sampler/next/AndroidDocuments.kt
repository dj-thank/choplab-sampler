package com.choplab.sampler.next

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.choplab.core.Location
import com.choplab.jvm.HostDocuments
import com.choplab.jvm.VerifiedLibraryInput
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Storage Access Framework documents behind opaque handles. URIs stay in this process and never enter a
 * Project. Only documents this app created may be discarded after a failed write.
 */
class AndroidDocuments(private val resolver: ContentResolver) : HostDocuments {
    private class Entry(val uri: Uri, val created: Boolean, val title: String? = null, val expectedHash: String? = null) {
        @Volatile var saveBeforeOpen = false
    }
    private val entries = ConcurrentHashMap<String, Entry>()
    private val unopened = ConcurrentHashMap.newKeySet<String>()

    /** A document the user picked to read. */
    fun opened(uri: Uri): Location = register(Entry(uri, created = false))
    /** App-private library file, selected explicitly. Its receipt is checked while copying into import scratch. */
    fun openedNamed(uri: Uri, title: String, expectedHash: String): Location {
        require(expectedHash.matches(Regex("[0-9a-f]{64}")))
        return register(Entry(uri, false, title, expectedHash))
    }
    /** A document the picker has just created for this app to fill. */
    fun created(uri: Uri): Location = register(Entry(uri, created = true)).also { unopened.add(it.handle) }
    fun uri(location: Location): Uri = entry(location).uri

    /** A picker may return the pending input through a different handle or tree grant. */
    internal fun sameProjectFile(opening: Location, saving: Location): Boolean {
        val source = uri(opening)
        val target = entry(saving)
        if (!sameDocument(source, target.uri)) {
            // Downloads and External Storage can expose the same file with unrelated IDs.
            target.saveBeforeOpen = true
            return false
        }
        // Retire only the output handle. Even a zero-byte input must survive shutdown cleanup.
        if (target.created && unopened.remove(saving.handle)) entries.remove(saving.handle, target)
        return true
    }

    private fun sameDocument(a: Uri, b: Uri): Boolean {
        if (a == b) return true
        if (a.scheme != ContentResolver.SCHEME_CONTENT || b.scheme != a.scheme ||
            a.authority.isNullOrEmpty() || a.authority != b.authority) return false
        return try {
            DocumentsContract.getDocumentId(a) == DocumentsContract.getDocumentId(b)
        } catch (_: IllegalArgumentException) {
            // A non-SAF content URI has no document ID. Its full URI was compared above.
            false
        }
    }

    override fun openInput(location: Location): InputStream {
        val entry = entry(location)
        val input = requireNotNull(resolver.openInputStream(entry.uri)) { "Document is unavailable" }
        return entry.expectedHash?.let { VerifiedLibraryInput(input, it) } ?: input
    }

    override fun openOutput(location: Location): OutputStream {
        val document = entry(location)
        require(document.created && unopened.remove(location.handle)) { "Output is not a fresh picker document" }
        // StreamFileServices calls this on IO, after staging. Never truncate an unverified save-and-open copy.
        if (document.saveBeforeOpen && !emptySaveTarget(document.uri)) {
            entries.remove(location.handle, document)
            throw IOException("Save and open requires a new, empty document")
        }
        // "wt" truncates, so a shorter file never keeps the tail of an earlier one.
        try {
            return requireNotNull(resolver.openOutputStream(document.uri, "wt")) { "Document is unavailable" }
        } catch (failure: Throwable) {
            unopened.add(location.handle)
            throw failure
        }
    }

    private fun reportedSize(uri: Uri): Long? = try {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            val size = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (size >= 0 && cursor.moveToFirst() && !cursor.isNull(size)) cursor.getLong(size).takeIf { it >= 0 } else null
        }
    } catch (_: Exception) { null }

    private fun emptySaveTarget(uri: Uri): Boolean {
        // Some providers omit SIZE. A regular read-only descriptor can still confirm a fresh file.
        val size = reportedSize(uri) ?: try {
            resolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        } catch (_: Exception) { null }
        return size == 0L
    }

    override fun abandonUnpublished(location: Location) {
        if (!unopened.remove(location.handle)) return
        val document = entries.remove(location.handle) ?: return
        if (!document.created) return
        // A provider may return an existing document. Never delete an unknown size or nonempty result.
        if (reportedSize(document.uri) == 0L) runCatching { DocumentsContract.deleteDocument(resolver, document.uri) }
    }

    /** After cancellation, release only handles that no writer has claimed. A picker may have returned
     * just as the editor closed, before the output coroutine ever started. */
    internal fun releaseUnclaimedOutputs() {
        for (handle in unopened.toList()) abandonUnpublished(Location(handle))
    }

    override fun displayName(location: Location): String? {
        entry(location).title?.let { return it }
        val uri = entry(location).uri
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    private fun releaseWriter(location: Location): Entry? {
        val entry = entries[location.handle] ?: return null
        if (!entry.created || location.handle in unopened) return null
        return entry.takeIf { entries.remove(location.handle, entry) }
    }

    override fun published(location: Location) { releaseWriter(location) }

    override fun discard(location: Location) {
        val entry = releaseWriter(location) ?: return
        runCatching { DocumentsContract.deleteDocument(resolver, entry.uri) }
    }

    private fun register(entry: Entry): Location = Location(UUID.randomUUID().toString()).also { entries[it.handle] = entry }
    private fun entry(location: Location): Entry = requireNotNull(entries[location.handle]) { "Unknown document" }
}
