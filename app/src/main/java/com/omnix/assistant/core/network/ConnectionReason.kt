package com.omnix.assistant.core.network

import java.io.IOException
import java.io.InterruptedIOException

internal const val SLOW_CONNECTION = "связь слишком медленная, попробуйте ещё раз"

/** Причина словами: «timeout» и имена узлов человеку ничего не говорят. */
internal fun IOException.connectionReason(): String =
    if (this is InterruptedIOException) SLOW_CONNECTION else "нет связи, попробуйте ещё раз"
