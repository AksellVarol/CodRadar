package com.aksell.codradar.export

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.aksell.codradar.db.CodDb
import java.io.File
import java.time.ZoneId

/** Builds the CSV text from the database and hands it out via SAF or a share intent. */
object Exporter {
    const val AUTHORITY = "com.aksell.codradar.exports"
    const val MIME = "text/csv"

    fun databaseCsv(ctx: Context): String {
        val db = CodDb.get(ctx)
        return CsvExport(ZoneId.systemDefault()).wholeDatabase(db.servers(), db.matches(), db.pings(), db.disconnects())
    }

    fun matchCsv(ctx: Context, matchId: Long): String? {
        val db = CodDb.get(ctx)
        val m = db.match(matchId) ?: return null
        return CsvExport(ZoneId.systemDefault()).singleMatch(m, db.server(m.serverIp), db.pings(matchId), db.disconnects(matchId))
    }

    fun databaseFileName() = CsvExport.databaseFileName(System.currentTimeMillis(), ZoneId.systemDefault())
    fun matchFileName(ctx: Context, matchId: Long) =
        CodDb.get(ctx).match(matchId)?.let { CsvExport.matchFileName(it, ZoneId.systemDefault()) } ?: "codradar-match-$matchId.csv"

    /** SAF: intent for the system "save as" picker; write with [writeTo] in onActivityResult. */
    fun createDocumentIntent(fileName: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(MIME).putExtra(Intent.EXTRA_TITLE, fileName)

    fun writeTo(ctx: Context, uri: Uri, text: String): Boolean = try {
        ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
    } catch (e: Exception) { false }

    /** Share sheet with the CSV attached (served by [ExportProvider] from cache/exports). */
    fun shareIntent(ctx: Context, fileName: String, text: String): Intent {
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }   // only old temporary share copies, never the database
        File(dir, fileName).writeText(text, Charsets.UTF_8)
        val uri = Uri.parse("content://$AUTHORITY/$fileName")
        val send = Intent(Intent.ACTION_SEND).setType(MIME).putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, fileName).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, fileName).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** Read-only provider for the temporary share copies (no AndroidX FileProvider). */
class ExportProvider : ContentProvider() {
    override fun onCreate() = true

    private fun fileFor(uri: Uri): File? {
        val name = uri.lastPathSegment ?: return null
        if (name.contains('/') || name.startsWith(".")) return null
        val f = File(File(context!!.cacheDir, "exports"), name)
        return if (f.isFile) f else null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("read only")
        val f = fileFor(uri) ?: throw java.io.FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = fileFor(uri) ?: return null
        val c = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        c.addRow(arrayOf<Any>(f.name, f.length()))
        return c
    }

    override fun getType(uri: Uri) = Exporter.MIME
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
