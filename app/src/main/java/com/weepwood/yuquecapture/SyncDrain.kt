package com.weepwood.yuquecapture

internal interface SyncQueue {
    fun queuePaused(): Boolean
    fun hasPending(): Boolean
    fun next(): LocalNote?
    fun transition(id: String,from: String,to: String,remote: Long? = null,failureCode: Int? = null,diagnostic: UploadDiagnostic? = null,receiptId: Long? = null,receiptSlug: String? = null,responseShape: String? = null): Boolean
}
internal enum class DrainOutcome { DONE, MORE }

/** Only pending rows may be sent. A non-idempotent attempt is durably claimed before POST. */
internal object SyncDrain {
    fun run(queue: SyncQueue,upload: (String) -> UploadResult,stopped: () -> Boolean,maxBatch: Int): DrainOutcome {
        var processed = 0
        while(!stopped() && processed < maxBatch) {
            if(queue.queuePaused()) return DrainOutcome.DONE
            val note = queue.next() ?: return DrainOutcome.DONE
            if(!queue.transition(note.id,"pending","sending")) continue
            // Even a thrown transport exception has an unknown server outcome.
            val result = try { upload(note.body) } catch (_: Exception) { UploadResult(UploadState.UNCERTAIN,diagnostic=UploadDiagnostic.RESPONSE_LOST) }
            val next = when(result.state) {
                UploadState.SENT -> "sent"
                UploadState.BLOCKED -> "blocked"
                UploadState.UNCERTAIN -> "uncertain"
            }
            check(queue.transition(note.id,"sending",next,result.id,result.httpCode,result.diagnostic,result.receiptId,result.receiptSlug,result.responseShape))
            processed++
            if(pausesQueue(result.httpCode)) return DrainOutcome.DONE
            if(result.state == UploadState.UNCERTAIN)
                return if(!stopped() && queue.hasPending()) DrainOutcome.MORE else DrainOutcome.DONE
        }
        return if(!stopped() && queue.hasPending()) DrainOutcome.MORE else DrainOutcome.DONE
    }
}
