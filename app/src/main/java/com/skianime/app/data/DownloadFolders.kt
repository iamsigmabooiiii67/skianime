package com.skianime.app.data

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException

internal fun appDownloadFolder(context: Context): String {
    val folder = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: File(context.filesDir, "downloads")
    if (!folder.isDirectory &&
        !folder.mkdirs()
    ) {
        throw IOException("Could not create the app download folder")
    }
    return Uri.fromFile(folder).toString()
}

internal fun downloadDirectory(context: Context, value: String, tree: Boolean = false): DocumentFile? {
    val uri = Uri.parse(value)
    return when (uri.scheme) {
        "file" -> appDownloadFile(context, uri)?.let(DocumentFile::fromFile)
        "content" -> if (tree || DocumentsContract.isTreeUri(uri)) DocumentFile.fromTreeUri(context, uri) else DocumentFile.fromSingleUri(context, uri)
        else -> null
    }
}

private fun appDownloadFile(context: Context, uri: Uri): File? {
    val file = File(uri.path ?: return null).canonicalFile
    val roots = listOfNotNull(
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
        File(context.filesDir, "downloads")
    )
    return file.takeIf {
        roots.any { root -> file == root.canonicalFile || file.path.startsWith(root.canonicalPath + File.separator) }
    }
}

internal fun persistDownloadFolder(context: Context, uri: Uri): String {
    context.contentResolver.takePersistableUriPermission(
        uri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    )
    val folder = downloadDirectory(context, uri.toString(), tree = true)
    if (folder?.isDirectory != true ||
        !folder.canWrite()
    ) {
        throw IOException("Choose a writable download folder")
    }
    return uri.toString()
}

internal fun launchDownloadFolderPicker(launch: () -> Unit): Boolean = try {
    launch()
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
