package com.example.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract

/** Outcome of attempting to open an export destination in an external viewer/file manager. */
sealed class OpenDestinationResult {
    data object Opened : OpenDestinationResult()
    data class Failed(val message: String) : OpenDestinationResult()
}

/**
 * Shared destination opener used by both the Create Audiobook wizard success card
 * and Recent Exports (F04). Never swallows launch errors silently and never substitutes
 * an unrelated base tree URI when a specific child folder URI is provided.
 */
object ExportDestinationOpener {

    fun openFolder(
        context: Context,
        folderUriString: String?,
        folderLabel: String = ""
    ): OpenDestinationResult {
        if (folderUriString.isNullOrBlank()) {
            return OpenDestinationResult.Failed("No output folder address is available for this export.")
        }
        val uri = runCatching { Uri.parse(folderUriString) }.getOrNull()
            ?: return OpenDestinationResult.Failed("The saved folder address is invalid.")

        val candidates = buildFolderViewUris(context, uri)
        for (candidate in candidates) {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(candidate, DocumentsContract.Document.MIME_TYPE_DIR)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launched = runCatching { context.startActivity(intent) }.isSuccess
            if (launched) return OpenDestinationResult.Opened
        }

        // Honest fallback: try ACTION_OPEN_DOCUMENT_TREE/OPEN_DOCUMENT only if provider rejects VIEW.
        val labelHint = if (folderLabel.isNotBlank()) " ($folderLabel)" else ""
        return OpenDestinationResult.Failed(
            "No file manager on this device could open that folder directly$labelHint. " +
                "Some providers ignore directory links; browse the saved files below if listed."
        )
    }

    fun openSingleFile(
        context: Context,
        fileUriString: String?,
        mimeType: String
    ): OpenDestinationResult {
        if (fileUriString.isNullOrBlank()) {
            return OpenDestinationResult.Failed("No file address is available for this export.")
        }
        val uri = runCatching { Uri.parse(fileUriString) }.getOrNull()
            ?: return OpenDestinationResult.Failed("The saved file address is invalid.")
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (runCatching { context.startActivity(intent) }.isSuccess) {
            OpenDestinationResult.Opened
        } else {
            OpenDestinationResult.Failed("No app on this device could open this file.")
        }
    }

    fun openRecord(context: Context, record: ExportRecord): OpenDestinationResult {
        val uriString = record.destinationUri
        if (uriString.isNullOrBlank()) {
            return OpenDestinationResult.Failed("No output location was recorded for this export.")
        }
        val isFolder = record.isFolderDestination ?: isTreeOnlyExportUri(uriString)
        return if (isFolder) {
            openFolder(context, uriString, record.destinationLabel)
        } else {
            openSingleFile(context, uriString, mimeTypeForExportRecord(record))
        }
    }

    /**
     * Derives supported Android document URIs using framework APIs (never string slicing).
     * Prefers the exact child document URI when present so compatible file managers open
     * the actual exported book folder instead of falling back to the base tree root.
     */
    private fun buildFolderViewUris(context: Context, uri: Uri): List<Uri> {
        val list = mutableListOf<Uri>()
        if (uri.scheme == "content") {
            val isTree = runCatching { DocumentsContract.isTreeUri(uri) }.getOrDefault(false)
            val isDoc = runCatching { DocumentsContract.isDocumentUri(context, uri) }.getOrDefault(false)
            if (isDoc) {
                list.add(uri)
            } else if (isTree) {
                runCatching {
                    DocumentsContract.buildDocumentUriUsingTree(
                        uri,
                        DocumentsContract.getTreeDocumentId(uri)
                    )
                }.getOrNull()?.let { list.add(it) }
            }
        }
        if (uri !in list) list.add(uri)
        return list
    }

    /** Returns true when the URI represents a folder that might be opened with a file manager. */
    fun isLikelyProviderRootOnly(uriString: String?): Boolean =
        !uriString.isNullOrBlank() && isTreeOnlyExportUri(uriString)
}
