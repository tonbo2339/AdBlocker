package io.github.tonbo2339.adblocker.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import io.github.tonbo2339.adblocker.ipc.Core
import io.github.tonbo2339.adblocker.ipc.CoreApi

/**
 * 画面のプロセスで使う Prefs の保存先。読み書きを、本体のプロセスの SharedPreferences に送る
 * (SharedPreferences は、プロセスごとに中身をメモリに持つので、2 つのプロセスで同じファイルを開くと食い違う)。
 * Prefs が使う操作だけを用意している (getAll と変更の通知は使わないので、無い)。
 */
internal class RemotePrefs(private val context: Context, private val store: String) : SharedPreferences {

    private fun get(key: String, type: String): Bundle? = Core.prefsGet(context, store, key, type)

    override fun getBoolean(key: String, defValue: Boolean) = get(key, CoreApi.T_BOOLEAN)?.getBoolean(CoreApi.K_VALUE) ?: defValue

    override fun getInt(key: String, defValue: Int) = get(key, CoreApi.T_INT)?.getInt(CoreApi.K_VALUE) ?: defValue

    override fun getLong(key: String, defValue: Long) = get(key, CoreApi.T_LONG)?.getLong(CoreApi.K_VALUE) ?: defValue

    override fun getFloat(key: String, defValue: Float) = get(key, CoreApi.T_FLOAT)?.getFloat(CoreApi.K_VALUE) ?: defValue

    override fun getString(key: String, defValue: String?): String? = get(key, CoreApi.T_STRING)?.getString(CoreApi.K_VALUE) ?: defValue

    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        get(key, CoreApi.T_STRING_SET)?.getStringArrayList(CoreApi.K_VALUE)?.toSet() ?: defValues

    override fun contains(key: String) = get(key, CoreApi.T_CONTAINS) != null

    override fun getAll(): Map<String, *> = throw UnsupportedOperationException("getAll is not available in the UI process")

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        throw UnsupportedOperationException("listeners are not available in the UI process")

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        throw UnsupportedOperationException("listeners are not available in the UI process")

    /** 書き換えを記録しておき、apply / commit のときに 1 回で送る (本体で同じ順に実行する)。 */
    private inner class Editor : SharedPreferences.Editor {
        private val ops = ArrayList<String>()
        private val keys = ArrayList<String>()
        private val types = ArrayList<String>()
        private val values = Bundle()

        private fun add(op: String, key: String, type: String, put: Bundle.(String) -> Unit = {}): Editor {
            values.put(ops.size.toString())
            ops += op
            keys += key
            types += type
            return this
        }

        override fun putBoolean(key: String, value: Boolean) = add(CoreApi.OP_PUT, key, CoreApi.T_BOOLEAN) { putBoolean(it, value) }

        override fun putInt(key: String, value: Int) = add(CoreApi.OP_PUT, key, CoreApi.T_INT) { putInt(it, value) }

        override fun putLong(key: String, value: Long) = add(CoreApi.OP_PUT, key, CoreApi.T_LONG) { putLong(it, value) }

        override fun putFloat(key: String, value: Float) = add(CoreApi.OP_PUT, key, CoreApi.T_FLOAT) { putFloat(it, value) }

        override fun putString(key: String, value: String?) = add(CoreApi.OP_PUT, key, CoreApi.T_STRING) { putString(it, value) }

        override fun putStringSet(key: String, values: Set<String>?) =
            add(CoreApi.OP_PUT, key, CoreApi.T_STRING_SET) { putStringArrayList(it, values?.let { v -> ArrayList(v) }) }

        override fun remove(key: String) = add(CoreApi.OP_REMOVE, key, "")

        override fun clear() = add(CoreApi.OP_CLEAR, "", "")

        override fun commit(): Boolean {
            send(commit = true)
            return true
        }

        override fun apply() = send(commit = false)

        private fun send(commit: Boolean) {
            if (ops.isEmpty()) return
            Core.prefsEdit(context, store, Bundle().apply {
                putStringArrayList(CoreApi.K_OPS, ops)
                putStringArrayList(CoreApi.K_KEYS, keys)
                putStringArrayList(CoreApi.K_TYPES, types)
                putBundle(CoreApi.K_VALUES, values)
                putBoolean(CoreApi.K_COMMIT, commit)
            })
            // ふつうの Editor と同じく、送った分は忘れる (同じ Editor で続けて書いても、前の分を送り直さない)
            ops.clear()
            keys.clear()
            types.clear()
            values.clear()
        }
    }
}
