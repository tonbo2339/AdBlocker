package io.github.tonbo2339.adblocker.ipc

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/** 本体のメインスレッドで実行して、終わるまで待つ (メインスレッドから呼べば、その場で実行する)。 */
internal object MainThread {
    private val handler = Handler(Looper.getMainLooper())

    fun <T> call(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask(block)
        handler.post(task)
        try {
            return task.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }
}
