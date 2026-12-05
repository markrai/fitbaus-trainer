package com.fitbaus.bikebridge.host.books

import android.util.Log
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import org.json.JSONException

internal object BooksNotationDiagnostics {
    const val TAG = "FitBausSTEM"
    private val checks = setOf("notation_identity", "notation_window_binding", "notation_policy",
        "notation_renderer", "notation_span_binding", "notation_span_join", "notation_image_refs",
        "notation_fields", "notation_number", "notation_digest", "notation_annotation")

    fun failure(error: Exception): String = when (error) {
        is BooksHttpFailure -> "http_${error.status.coerceIn(100, 599)}"
        is SocketTimeoutException -> "timeout"
        is InterruptedIOException -> "interrupted"
        is JSONException -> "json"
        is IllegalArgumentException -> error.message?.takeIf { it in checks } ?: "validation"
        is IOException -> "io"
        else -> "unexpected"
    }

    fun report(event: String) {
        runCatching { Log.i(TAG, event) }
    }
}
