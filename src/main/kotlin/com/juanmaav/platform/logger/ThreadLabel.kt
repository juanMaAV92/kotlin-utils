package com.juanmaav.platform.logger

/** Value of the `thread` field: the thread's name or, when it is blank (usual for virtual threads), `virtual-<id>`. */
public fun threadLabel(thread: Thread = Thread.currentThread()): String = threadLabel(thread.name, thread.threadId())

internal fun threadLabel(
    name: String,
    id: Long,
): String = name.ifBlank { "virtual-$id" }
