package app.sharehop.data.transfer

import app.sharehop.transfer.Conflict
import app.sharehop.transfer.ConflictDecision
import app.sharehop.transfer.ConflictHandler
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

class PendingConflict(val conflict: Conflict, val answer: CompletableDeferred<ConflictDecision>)

/** Bridges the engine (suspends) and the UI dialog. The job simply waits, even in the background, until answered. */
@Singleton
class ConflictCoordinator @Inject constructor() : ConflictHandler {
    private val _pending = MutableStateFlow<PendingConflict?>(null)
    val pending: StateFlow<PendingConflict?> = _pending

    override suspend fun resolve(conflict: Conflict): ConflictDecision {
        val p = PendingConflict(conflict, CompletableDeferred())
        _pending.value = p
        try { return p.answer.await() } finally { if (_pending.value === p) _pending.value = null }
    }

    fun answer(p: PendingConflict, d: ConflictDecision) { p.answer.complete(d) }
}
