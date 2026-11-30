package io.github.weicheng14159.einknfc.collection

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns

/** Copies pictures picked with the system file picker into a [CollectionStore]. */
object FolderImport {

    private class Doc(val id: String, val name: String, val mime: String)

    /**
     * Imports every image under the folder [treeUri] (sub-folders included) into collection [name].
     * Sub-folder names prefix the file names so the original order (e.g. 01_Kidney, 02_Liver) is kept.
     * Returns the number of images copied.
     */
    fun importTree(context: Context, store: CollectionStore, treeUri: Uri, name: String, progress: (Int) -> Unit = {}): Int {
        val resolver = context.contentResolver
        var copied = 0
        fun walk(parentId: String, prefix: String) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            val docs = mutableListOf<Doc>()
            resolver.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) docs += Doc(c.getString(0), c.getString(1).orEmpty(), c.getString(2).orEmpty())
            }
            for (doc in docs.sortedWith(compareBy(NaturalOrder) { it.name })) {
                when {
                    doc.mime == DocumentsContract.Document.MIME_TYPE_DIR -> walk(doc.id, "$prefix${doc.name}__")
                    CollectionStore.isImageName(doc.name) -> {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, doc.id)
                        resolver.openInputStream(uri)?.use { store.add(name, prefix + doc.name, it) } ?: continue
                        copied++
                        progress(copied)
                    }
                }
            }
        }
        walk(DocumentsContract.getTreeDocumentId(treeUri), "")
        return copied
    }

    /** Copies individually picked pictures into collection [name]. Returns the number copied. */
    fun importFiles(context: Context, store: CollectionStore, uris: List<Uri>, name: String): Int {
        val resolver = context.contentResolver
        var copied = 0
        uris.forEachIndexed { i, uri ->
            val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
            val fileName = displayName?.takeIf { CollectionStore.isImageName(it) } ?: "photo_${System.currentTimeMillis()}_$i.jpg"
            resolver.openInputStream(uri)?.use { store.add(name, fileName, it); copied++ }
        }
        return copied
    }

    /** The folder's display name, used as the collection name. */
    fun folderName(context: Context, treeUri: Uri): String {
        val rootDoc = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val name = runCatching {
            context.contentResolver.query(rootDoc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        return CollectionStore.safeName(name ?: DocumentsContract.getTreeDocumentId(treeUri).substringAfterLast(':').substringAfterLast('/'))
    }
}
