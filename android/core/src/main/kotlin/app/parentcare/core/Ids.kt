package app.parentcare.core

import java.util.UUID

fun interface IdGenerator {
    fun newId(): String
}

object UuidIds : IdGenerator {
    override fun newId(): String = UUID.randomUUID().toString()
}

/** Deterministic ids for tests. Fails loudly rather than repeating one. */
class FixedIds(vararg ids: String) : IdGenerator {
    private val queue = ArrayDeque(ids.toList())
    override fun newId(): String =
        queue.removeFirstOrNull() ?: error("FixedIds ran out")
}
