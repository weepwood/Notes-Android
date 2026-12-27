package com.weepwood.yuquecapture

internal interface SyncQueue {
    fun queuePaused(): Boolean
    fun hasPending(): Boolean
    fun next(): LocalNote?
    fun transition(id: String,from: String,to: String,remote: Long? = null,failureCode: Int? = null,diagnostic: UploadDiagnostic? = null,receiptId: Long? = null,receiptSlug: String? = null,responseShape: String? = null): Boolean

    /** SQLite wraps both the claim and collision fallback in the same transaction. */
    fun finishUpload(id: String, result: UploadResult): UploadState {
        val next = when (result.state) {
            UploadState.SENT -> "sent"
            UploadState.BLOCKED -> "blocked"
            UploadState.UNCERTAIN -> "uncertain"
        }
        val remote = result.id.takeIf { result.state == UploadState.SENT }
        if (transition(id,"sending",next,remote,result.httpCode,result.diagnostic,
                result.receiptId,result.receiptSlug,result.responseShape)) return result.state
        // Do not undo a stale claim. Only a still-sending row can retain the conflicting receipt.
        check(remote != null && transition(id,"sending","uncertain",failureCode=result.httpCode,
            diagnostic=UploadDiagnostic.CONFLICTING_RECEIPT,receiptId=remote,
            receiptSlug=result.receiptSlug,responseShape=result.responseShape))
        return UploadState.UNCERTAIN
    }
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
            // The worker may stop while SQLite claims this row. Only before invoking
            // upload do we know that returning it to pending cannot repeat a POST.
            if (stopped()) {
                check(queue.transition(note.id, "sending", "pending"))
                return DrainOutcome.DONE
            }
            // Even a thrown transport exception has an unknown server outcome.
            val result = try { checkedReceipt(upload(note.body)) } catch (_: Exception) { UploadResult(UploadState.UNCERTAIN,diagnostic=UploadDiagnostic.RESPONSE_LOST) }
            val recorded = queue.finishUpload(note.id,result)
            processed++
            if(pausesQueue(result.httpCode)) return DrainOutcome.DONE
            if(recorded == UploadState.UNCERTAIN)
                return if(!stopped() && queue.hasPending()) DrainOutcome.MORE else DrainOutcome.DONE
        }
        return if(!stopped() && queue.hasPending()) DrainOutcome.MORE else DrainOutcome.DONE
    }

    // Never commit an impossible success, even if a future transport adapter emits one.
    private fun checkedReceipt(result: UploadResult): UploadResult {
        if (result.state != UploadState.SENT) return result
        val reason = when {
            result.id == null || result.id <= 0 -> UploadDiagnostic.MISSING_ID
            result.receiptId != null && result.receiptId != result.id -> UploadDiagnostic.CONFLICTING_RECEIPT
            else -> return result
        }
        return UploadResult(UploadState.UNCERTAIN, httpCode = result.httpCode,
            diagnostic = reason, responseShape = result.responseShape)
    }
}
