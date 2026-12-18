package com.skydive.fold.core.llm

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

/**
 * True coroutine-cancellable OkHttp execution:
 * When the user taps Stop or issues a new command, the underlying HTTP/2 stream is
 * aborted immediately and any in-flight Response body is closed cleanly (0 stream leaks).
 */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) {
                cont.resume(response) {
                    runCatching { response.close() }
                }
            } else {
                runCatching { response.close() }
            }
        }
    })
}
