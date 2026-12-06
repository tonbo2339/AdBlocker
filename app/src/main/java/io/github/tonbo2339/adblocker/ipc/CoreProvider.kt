package io.github.tonbo2339.adblocker.ipc

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import java.io.IOException

/**
 * 画面のプロセスからの呼び出しを、本体のプロセスで受ける (外には公開しない。manifest で exported="false")。
 * 中身は CoreHandlers。例外は Bundle に入れて返し、Core が呼んだ側で投げ直す。
 */
class CoreProvider : ContentProvider() {

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val app = context?.applicationContext ?: context ?: return null
        return try {
            CoreHandlers.handle(app, method, arg, extras ?: Bundle.EMPTY)
        } catch (e: Exception) {
            Bundle().apply {
                putString(CoreApi.K_ERROR, e.toString())
                putBoolean(CoreApi.K_ERROR_IO, e is IOException)
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
