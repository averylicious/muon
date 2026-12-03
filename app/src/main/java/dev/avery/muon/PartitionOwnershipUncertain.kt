package dev.avery.muon

import java.io.IOException

/**
 * The exact possibly-live native owner after a construction or close ended unknown; failure before a
 * factory returns is not evidence that no resource exists.
 *
 * The quarantine rule, stated once for every unknown close in this package: the exact owner and its
 * [SavedStorageBarrier] permit stay reachable until process teardown (see
 * [SavedStorageBarrier.Lease.quarantine]). Nothing may then retry cleanup, delete files or rows, release
 * the native cache, adopt a replacement or make an exclusive operation appear safe.
 */
internal class PartitionOwnershipUncertain(val owner:Any,cause:Throwable):
    IOException(cause.message ?: "Partition native ownership remains uncertain",cause)
