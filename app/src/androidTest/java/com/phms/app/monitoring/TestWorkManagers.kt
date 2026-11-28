package com.phms.app.monitoring

import android.content.Context
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.util.concurrent.ListenableFuture

/**
 * A test WorkManager whose workers start and then hold (never finish, never touch phms.db or post
 * anything), so enqueued requests stay pending and uniqueness can be observed. Needed because a
 * CoroutineWorker runs on its own dispatcher, so a paused executor alone would still run real work.
 */
internal object HoldingWorkManager {
    private class Holding(context: Context, params: WorkerParameters) : ListenableWorker(context, params) {
        // The completer must stay referenced: CallbackToFutureAdapter fails the future if it is garbage collected.
        override fun startWork(): ListenableFuture<Result> = CallbackToFutureAdapter.getFuture { completer -> held += completer; "held" }
    }

    private val held = java.util.Collections.synchronizedList(mutableListOf<CallbackToFutureAdapter.Completer<ListenableWorker.Result>>())

    fun install(context: Context): WorkManager {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setMinimumLoggingLevel(android.util.Log.ERROR)
                .setWorkerFactory(object : WorkerFactory() {
                    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                        Holding(appContext, workerParameters)
                })
                .build()
        )
        return WorkManager.getInstance(context)
    }
}
