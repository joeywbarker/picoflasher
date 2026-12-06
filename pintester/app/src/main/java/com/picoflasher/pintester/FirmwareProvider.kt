package com.picoflasher.pintester

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Hands the bundled tester firmware to Pico Flasher, read only:
 * content://com.picoflasher.pintester.firmware/PicoPinTester-fw-v<version>.uf2
 */
class FirmwareProvider : ContentProvider() {

    override fun onCreate() = true

    private fun file(): File {
        val ctx = context ?: throw FileNotFoundException("No context")
        val out = File(ctx.cacheDir, fileName(ctx))
        if (!out.exists()) {
            ctx.cacheDir.listFiles()?.filter { it.name.endsWith(".uf2") }?.forEach { it.delete() }
            val tmp = File(ctx.cacheDir, "fw.tmp")
            ctx.assets.open(ASSET).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            tmp.renameTo(out)
        }
        return out
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Read only")
        return ParcelFileDescriptor.open(file(), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val f = file()
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map { if (it == OpenableColumns.SIZE) f.length() else if (it == OpenableColumns.DISPLAY_NAME) f.name else null })
        }
    }

    override fun getType(uri: Uri) = "application/octet-stream"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        const val ASSET = "pintester.uf2"
        private const val AUTHORITY = "com.picoflasher.pintester.firmware"

        /** Version of the firmware inside this APK, written next to it by the build. Null if the APK has none. */
        fun bundledVersion(ctx: Context): String? =
            runCatching { ctx.assets.open("$ASSET.version").bufferedReader().use { it.readText().trim() } }.getOrNull()

        fun fileName(ctx: Context) = "PicoPinTester-fw-v${bundledVersion(ctx) ?: "unknown"}.uf2"

        fun uri(ctx: Context): Uri = Uri.parse("content://$AUTHORITY/${fileName(ctx)}")
    }
}
