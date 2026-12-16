package com.opensolr.notes.net

import java.io.IOException

/** The Opensolr session is gone: sign in again. */
class SignInRequiredException : IOException("Opensolr sign-in required")

open class ServiceException(message: String) : IOException(message)

class RateLimitedException(val retryAfterSeconds: Long) : IOException("Rate limited")

class QuotaExceededException(val resetsAt: String?) : IOException("Monthly AI quota reached")

class VectorNotAllowedException : IOException("Vectors are not part of this plan")

class IndexMissingException : IOException("The notes index does not exist")

class IndexLimitException : IOException("No room for another index on this plan")

class EndpointMissingException : java.io.IOException("Endpoint not available")

/** What went wrong in the reader's words: no connection says so, anything else is what Opensolr answered. */
fun Throwable.said(context: android.content.Context): String = when (this) {
    is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException, is java.net.SocketTimeoutException ->
        context.getString(com.opensolr.notes.R.string.no_connection)
    else -> message ?: javaClass.simpleName
}
