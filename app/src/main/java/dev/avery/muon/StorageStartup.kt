package dev.avery.muon

import java.io.IOException

/** One process owner, in place before any shelf's native cache opens. A failed constructor is never
 * retried over possibly live participants; its retained handles follow [PartitionOwnershipUncertain].
 */
internal class StorageStartup<T : Any>(private val capacity: Int = 16) {
    init { require(capacity in 1..16) }
    private enum class Phase { New, Opening, Open, Uncertain }
    private var phase = Phase.New
    private var opened: T? = null
    private val handles = arrayOfNulls<Any>(capacity)
    private var count = 0
    @get:Synchronized internal val retained: Int get() = count

    /** Registers each returned resource before its dependent participant opens. A throwing allocation
     * leaves unknown partial state, so the process owner refuses every later retry; the factory must
     * not destroy an owner whose worker or close is still uncertain.
     */
    inner class Opening internal constructor() {
        fun <R : Any> own(factory: () -> R): R = synchronized(this@StorageStartup) {
            check(phase == Phase.Opening) { "Storage startup is no longer opening" }
            if (count == handles.size) throw IOException("Storage startup ownership budget full")
            val slot = count++
            handles[slot] = factory // Keep the attempted construction closure if it fails partway.
            factory().also { handles[slot] = it }
        }
    }

    @Synchronized fun open(factory: (Opening) -> T): T {
        when (phase) {
            Phase.Open -> return requireNotNull(opened)
            Phase.Opening -> throw IOException("Storage startup is already active")
            Phase.Uncertain -> throw IOException("Saved storage startup failed; fully restart Muon before retrying")
            Phase.New -> Unit
        }
        phase = Phase.Opening
        return try {
            factory(Opening()).also { opened = it; phase = Phase.Open }
        } catch (failure: Throwable) {
            phase = Phase.Uncertain
            throw failure
        }
    }
}
