package dev.nostafobic.qefto.phonecopy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import android.system.Os
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.SyncFailedException

/**
 * An emergency file in a place Android's folder picker handed out: a USB drive above all, which no app reaches by its path.
 * [tree] is what was picked, [name] the folder in it, or "" for the picked one itself.
 */
internal class TreeShelf(context: Context, private val tree: Uri, private val name: String) : Shelf {
    private val resolver = context.applicationContext.contentResolver
    private var folder: Uri? = null
    private val files = LinkedHashMap<String, Uri>()

    /** A drive that was pulled out answers in many ways; here it's one. */
    private fun <T> io(block: () -> T): T = try { block() } catch (e: IOException) { throw e } catch (e: RuntimeException) { throw IOException(e) }

    private val top: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    private fun children(of: Uri, folders: Boolean): Map<String, Uri> = io {
        val all = LinkedHashMap<String, Uri>()
        (resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(of)), arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)
            ?: throw IOException("No answer")).use { c ->
            while (c.moveToNext()) if ((c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) == folders) all[c.getString(1) ?: continue] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        all
    }

    /** The folders in the picked place, by name. */
    fun folders(): List<String> = children(top, folders = true).keys.toList()

    private fun place(make: Boolean): Uri? = folder ?: (if (name.isEmpty()) top else children(top, folders = true)[name] ?: if (make) io { DocumentsContract.createDocument(resolver, top, DocumentsContract.Document.MIME_TYPE_DIR, name) } ?: throw IOException("No folder") else null).also { folder = it }

    override fun names(): List<String> {
        val all = children(place(make = false) ?: throw IOException("No folder"), folders = false)
        files.clear(); files.putAll(all)
        return all.keys.toList()
    }

    override fun open(name: String): Bytes? {
        for (again in listOf(false, true)) {
            if (again || name !in files) names()
            val at = files[name] ?: return null
            val pipe = try { io { resolver.openFileDescriptor(at, "r") } } catch (e: IOException) { if (again) throw e; null } ?: continue
            return ChannelBytes(FileInputStream(pipe.fileDescriptor).channel) { pipe.close() }
        }
        return null
    }

    override fun create(name: String): Sink = io {
        val into = place(make = true)!!
        if (files.isEmpty()) runCatching { names() }
        // Made anew, as [FolderShelf] does; a place that won't delete is at least asked to start over ("wt").
        files[name]?.let { old -> if (runCatching { DocumentsContract.deleteDocument(resolver, old) }.getOrDefault(false)) files.remove(name) }
        val at = files[name] ?: DocumentsContract.createDocument(resolver, into, if (name.endsWith(".txt")) "text/plain" else "application/octet-stream", name)?.also { files[name] = it } ?: throw IOException("No file")
        val pipe = resolver.openFileDescriptor(at, "wt") ?: throw IOException("No file")
        Written(pipe)
    }

    private class Written(private val pipe: ParcelFileDescriptor) : Sink() {
        private val out = FileOutputStream(pipe.fileDescriptor)
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        // Some places can't say that it's really down; everything is read back afterwards anyway.
        override fun sync() { try { pipe.fileDescriptor.sync() } catch (_: SyncFailedException) {} }
        override fun close() { try { out.flush() } finally { pipe.close() } }
    }

    override fun delete(name: String) { io { (files[name] ?: run { names(); files[name] })?.let { DocumentsContract.deleteDocument(resolver, it); files.remove(name) } } }

    /** The folder itself, if nothing is left in it. */
    fun deleteFolder() { io { if (name.isNotEmpty() && names().isEmpty()) folder?.let { DocumentsContract.deleteDocument(resolver, it) }; folder = null } }

    /** Android doesn't say what's free in a picked place, but a file in it does. */
    override fun free(): Long = io {
        runCatching { names() }
        if (EmergencyFile.README !in files) create(EmergencyFile.README).close()
        runCatching { resolver.openFileDescriptor(files.getValue(EmergencyFile.README), "r")?.use { p -> Os.fstatvfs(p.fileDescriptor).let { it.f_bavail * it.f_frsize } } }.getOrNull() ?: -1L
    }

    /** Whether it can be written to, and read anywhere in it, as an emergency file needs; leaves nothing behind. */
    fun works(): Boolean = runCatching {
        val test = "qefto-test.tmp"
        create(test).use { it.write(ByteArray(64) { i -> i.toByte() }, 0, 64); it.sync() }
        try { open(test)!!.use { b -> val one = ByteArray(1); b.size == 64L && b.read(40, one, 0, 1) == 1 && one[0].toInt() == 40 } } finally { delete(test) }
    }.getOrDefault(false)
}

/**
 * A picked place stays Qefto's after a restart only if it's asked for. The same place may be somebody's download folder, which
 * asked for it before: then it isn't given back here. Returns whether this asking was the first.
 */
internal object Lease {
    fun take(context: Context, at: String, write: Boolean): Boolean {
        if (!at.startsWith("content:")) return false
        val uri = Uri.parse(at)
        val had = runCatching { context.contentResolver.persistedUriPermissions.any { it.uri == uri } }.getOrDefault(true)
        return runCatching { context.contentResolver.takePersistableUriPermission(uri, flags(write)) }.isSuccess && !had
    }
    fun giveBack(context: Context, at: String, write: Boolean) { runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(at), flags(write)) } }
    private fun flags(write: Boolean) = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
}

/** A drive or a card that's in the phone now. [folder]: its top where Qefto reaches it by path; else the picker has to hand it out. */
internal class Drive(val where: Where, val name: String, val folder: File?, val ask: Intent)

internal object Drives {
    private const val STORAGE = "com.android.externalstorage.documents"
    /** Android calls a USB drive one in its name and tells nobody otherwise. */
    private fun usb(context: Context, v: StorageVolume) = v.getDescription(context).orEmpty().contains("usb", ignoreCase = true)

    internal var look: (Context) -> List<Drive> = { context ->
        runCatching { context.getSystemService(StorageManager::class.java).storageVolumes }.getOrDefault(emptyList()).filter { !it.isPrimary && it.isRemovable && it.state == Environment.MEDIA_MOUNTED }.map { v ->
            val where = if (usb(context, v)) Where.Usb else Where.Card
            Drive(where, v.getDescription(context).orEmpty().ifBlank { where.title }, v.directory?.takeIf { EmergencyContent.files() && it.canWrite() }, v.createOpenDocumentTreeIntent())
        }
    }

    /** Where a picked place really is, whatever was asked for: one on this phone must never pass for a USB drive. */
    fun of(context: Context, picked: Uri, wanted: Where): Pair<Where, String> {
        if (picked.authority != STORAGE) return Where.Else to runCatching { context.packageManager.resolveContentProvider(picked.authority.orEmpty(), 0)?.applicationInfo?.loadLabel(context.packageManager)?.toString() }.getOrNull().orEmpty()
        val volume = runCatching { DocumentsContract.getTreeDocumentId(picked) }.getOrDefault("").substringBefore(':')
        if (volume == "primary" || volume == "home" || volume.isEmpty()) return Where.Phone to ""
        val v = runCatching { context.getSystemService(StorageManager::class.java).storageVolumes.firstOrNull { it.uuid.equals(volume, ignoreCase = true) } }.getOrNull()
        // One Android doesn't know by this name can be a part of the phone too ("adopted" cards): not a drive then.
        if (v == null) return Where.Else to volume
        return (if (!v.isRemovable) Where.Phone else if (usb(context, v)) Where.Usb else if (wanted == Where.Usb) Where.Usb else Where.Card) to v.getDescription(context).orEmpty()
    }

    /** The emergency files in a picked place: itself, or the folders in it, the newest day first. */
    fun finds(context: Context, tree: Uri): List<Pair<String, Shelf>> {
        fun holds(s: Shelf) = runCatching { s.names() }.getOrDefault(emptyList()).any { it == EmergencyFile.LIST || it == EmergencyFile.COPY }
        val top = TreeShelf(context, tree, "")
        if (holds(top)) return listOf("" to top)
        return top.folders().sortedWith(compareBy<String> { !it.startsWith(EmergencyFile.FOLDER) }.thenByDescending { it }).take(60).map { it to TreeShelf(context, tree, it) }.filter { holds(it.second) }
    }

    /** A .zip that was picked. */
    fun zip(context: Context, picked: Uri): Shelf {
        val pipe = try { context.contentResolver.openFileDescriptor(picked, "r") } catch (e: Exception) { null } ?: throw EmergencyException(EmergencyException.Why.Gone)
        return try { ZipReading(ChannelBytes(FileInputStream(pipe.fileDescriptor).channel) { pipe.close() }) } catch (e: IOException) { pipe.close(); throw EmergencyException(EmergencyException.Why.NotOne) }
    }
}
