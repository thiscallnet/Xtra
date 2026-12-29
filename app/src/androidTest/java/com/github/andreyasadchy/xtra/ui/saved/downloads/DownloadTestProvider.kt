package com.github.andreyasadchy.xtra.ui.saved.downloads

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File

/** A tree backed only by this test's temporary directory. */
internal class DownloadTestProvider(root: File) : DocumentsProvider() {
    private val root = root.canonicalFile
    val tree = DocumentsContract.buildTreeDocumentUri("test.downloads", "downloads")

    var onRead: (() -> Unit)? = null
    var listingIncomplete = false
    var denyCreation = false
    var denyDeletion = false
    var onCreateOutput: (() -> Unit)? = null

    fun uri(file: File, grant: File? = null): Uri {
        val access = grant?.let { DocumentsContract.buildTreeDocumentUri(tree.authority, id(it)) } ?: tree
        return DocumentsContract.buildDocumentUriUsingTree(access, id(file))
    }

    @androidx.annotation.RequiresApi(29)
    fun wrap(base: Context): Context {
        attachInfo(base, ProviderInfo().apply {
            authority = tree.authority
            exported = true
            grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
            writePermission = Manifest.permission.MANAGE_DOCUMENTS
        })
        val resolver = ContentResolver.wrap(this)
        return object : ContextWrapper(base) {
            override fun getContentResolver() = resolver
        }
    }

    private fun id(file: File) = "downloads/" + file.canonicalFile.relativeTo(root).invariantSeparatorsPath

    private fun file(id: String): File {
        if (id == "downloads") return root
        return File(root, id.removePrefix("downloads/")).canonicalFile.also {
            check(it.startsWith(root))
        }
    }

    override fun onCreate() = true
    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        documentId.startsWith("$parentDocumentId/")

    override fun queryRoots(projection: Array<out String>?) = error("No root discovery expected")

    override fun queryDocument(documentId: String, projection: Array<out String>?) =
        rows(listOfNotNull(file(documentId).takeIf { it.exists() })).apply {
            if (listingIncomplete) extras = Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, true) }
        }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) =
        rows(requireNotNull(file(parentDocumentId).listFiles()).toList()).apply {
            if (listingIncomplete && file(parentDocumentId) != root) {
                extras = Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, true) }
            }
        }

    private fun rows(files: List<File>) = MatrixCursor(
        arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
    ).apply {
        files.forEach { child ->
            addRow(arrayOf(id(child), child.name, if (child.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"))
        }
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (denyCreation) throw SecurityException("No write access")
        val destination = File(file(parentDocumentId), displayName)
        check(destination.createNewFile())
        onCreateOutput?.invoke()
        return id(destination)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode == "r") onRead?.invoke()
        return ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))
    }

    override fun deleteDocument(documentId: String) {
        if (denyDeletion) throw SecurityException("No write access")
        check(file(documentId).delete())
    }
}
