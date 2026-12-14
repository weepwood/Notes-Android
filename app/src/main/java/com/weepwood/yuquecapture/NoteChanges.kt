package com.weepwood.yuquecapture

import java.util.concurrent.CopyOnWriteArraySet

/** Process-local notification after a durable local note mutation. Never carries note content. */
internal class NoteChanges {
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    fun add(listener: () -> Unit) { listeners.add(listener) }
    fun remove(listener: () -> Unit) { listeners.remove(listener) }
    fun publish() { listeners.forEach { runCatching { it() } } }
}
internal val noteChanges = NoteChanges()
