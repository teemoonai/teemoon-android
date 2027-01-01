// Ported from teemoon/Chat/SendGate.swift (iOS port pending (1.3.2))
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability

sealed interface SendDecision {
    class Send(val clearance: SendClearance) : SendDecision
    class Ask(val question: SendQuestion) : SendDecision
    class Refuse(val refusal: SendRefusal) : SendDecision
}

sealed interface RequestDecision {
    class Go(val permit: SendPermit) : RequestDecision
    class Stop(val refusal: SendRefusal) : RequestDecision
}

class SendPermit internal constructor(val place: Provider, val apiKey: String?, val protection: Protection, internal val ageAnswered: Boolean) {
    val seal: Protection.Sealed? get() = when (protection) {
        is Protection.Sealed -> protection
        is Protection.Plain, is Protection.OnDevice -> null
    }
}

sealed interface Protection {
    class Sealed private constructor(val context: TeeContext, val peer: E2EEPeer) : Protection {
        internal companion object {
            fun of(context: TeeContext?): Sealed? = context?.e2eePeer?.let { Sealed(context, it) }
        }
    }

    class Plain private constructor() : Protection {
        internal companion object {
            fun of(request: SendRequest): Plain? =
                if (request.place.isLocal || request.startedAttestable || request.promisesSeal) null else Plain()
        }
    }

    class OnDevice private constructor(val modelID: String) : Protection {
        internal companion object {
            fun of(place: Provider): OnDevice? = place.localModelID?.let(::OnDevice)
        }
    }
}

class SendQuestion internal constructor(
    val kind: ConfidentialSession.PendingKind,
    val unanswered: SendRefusal,
    internal val request: SendRequest,
    internal val record: String?,
    internal val context: TeeContext?,
)

class SendRefusal internal constructor(val reason: Reason, val moment: Moment) {
    sealed interface Reason {
        data object MissingModel : Reason
        data object ImagesNotSeen : Reason
        data object EngineBusy : Reason
        data object PlaceChanged : Reason
        data object HeldForSignature : Reason
        data object NoSeal : Reason
        data object NoLongerEncrypted : Reason
        data object ChecksChanged : Reason
        data object StillRunning : Reason
        data object KeyRejected : Reason
        data class Blocked(val framing: BlockFraming?) : Reason
        data class HardFailure(val cause: String?, val framing: BlockFraming?) : Reason
    }

    enum class Moment { BEFORE_FIRST, BETWEEN_REQUESTS, BEFORE_RETRY }
}

enum class Asker { CHAT, TITLE }

class SendRequest(
    val place: Provider,
    val apiKey: String?,
    val asker: Asker,
    val images: Int,
    val seesImages: Boolean,
    val startedAttestable: Boolean,
) {
    internal val promisesSeal: Boolean get() = ProviderCapability.ATTESTATION in place.capabilities
}

class SendGate(internal val session: ConfidentialSession?, internal val now: Now) {
    interface Now {
        fun tapStands(): Boolean
        fun addressStands(): Boolean
        fun stillPicked(): Boolean
        fun addressPicked(): String?
        fun engineBusy(): Boolean
    }

    sealed interface Reading {
        data object Clear : Reading
        data object Ask : Reading
        data class Refuse(val reason: SendRefusal.Reason) : Reading
    }

    companion object {
        fun unfit(place: Provider, images: Int, seesImages: Boolean): SendRefusal.Reason? = when {
            place.model.isBlank() -> SendRefusal.Reason.MissingModel
            images > 0 && !seesImages -> SendRefusal.Reason.ImagesNotSeen
            else -> null
        }

        fun read(policy: TrustSendPolicy, accepted: Boolean, pending: Boolean, sealed: Boolean, soft: Boolean, framing: BlockFraming?): Reading = when (policy) {
            TrustSendPolicy.BLOCK -> Reading.Refuse(SendRefusal.Reason.Blocked(framing))
            TrustSendPolicy.CONFIRM, TrustSendPolicy.ALLOW -> when {
                policy == TrustSendPolicy.CONFIRM && !accepted ->
                    if (sealed && (pending || soft)) Reading.Ask else Reading.Refuse(SendRefusal.Reason.ChecksChanged)
                !pending -> Reading.Clear
                !sealed -> Reading.Refuse(SendRefusal.Reason.StillRunning)
                accepted -> Reading.Clear
                else -> Reading.Ask
            }
        }

        internal fun unanswered(policy: TrustSendPolicy): SendRefusal.Reason = when (policy) {
            TrustSendPolicy.CONFIRM -> SendRefusal.Reason.ChecksChanged
            TrustSendPolicy.ALLOW -> SendRefusal.Reason.StillRunning
            TrustSendPolicy.BLOCK -> SendRefusal.Reason.Blocked(null)
        }
    }

    suspend fun decide(request: SendRequest): SendDecision {
        unfit(request.place, request.images, request.seesImages)?.let { return refuse(it) }
        val context = session?.prepareTurn(request.place)
        if (!now.tapStands()) return refuse(SendRefusal.Reason.PlaceChanged)
        return judge(request, context, soft = session?.softButSealed == true, asked = null)
    }

    fun sendAnyway(question: SendQuestion, answered: String?): SendDecision {
        val request = question.request
        if (now.engineBusy()) return refuse(SendRefusal.Reason.EngineBusy)
        if (!now.tapStands()) return refuse(SendRefusal.Reason.PlaceChanged)
        val s = session ?: return refuse(SendRefusal.Reason.NoSeal)
        val context = if (s.ownsTurn(request.place)) s.freshTeeContext(question.context) else question.context
        if (wentPlain(request, Protection.Sealed.of(context))) return refuse(SendRefusal.Reason.NoLongerEncrypted)
        if (s.confirmationKey(s.sendPending) == (answered ?: question.record)) s.rememberConfirmation(s.sendPending)
        return judge(request, context, soft = false, asked = question)
    }

    fun decideNow(request: SendRequest): SendDecision {
        titleStop(request)?.let { return refuse(it) }
        return cleared(request, if (request.promisesSeal) session?.currentTeeContext() else null, pending = false)
    }

    private fun refuse(reason: SendRefusal.Reason) = SendDecision.Refuse(SendRefusal(reason, SendRefusal.Moment.BEFORE_FIRST))

    private fun judge(request: SendRequest, context: TeeContext?, soft: Boolean, asked: SendQuestion?): SendDecision {
        val s = session ?: return cleared(request, context, pending = false)
        val pending = s.sendPending
        return when (val reading = read(s.sendPolicy, s.hasConfirmed(pending), pending, sealed = context?.e2eePeer != null, soft = soft, framing = s.blockFraming)) {
            Reading.Clear -> cleared(request, context, pending)
            Reading.Ask -> SendDecision.Ask(SendQuestion(s.pendingKind ?: ConfidentialSession.PendingKind.HARDWARE,
                asked?.unanswered ?: SendRefusal(unanswered(s.sendPolicy), SendRefusal.Moment.BEFORE_FIRST), request, s.confirmationKey(pending = true), context))
            is Reading.Refuse -> refuse(reading.reason)
        }
    }

    private fun wentPlain(request: SendRequest, seal: Protection.Sealed?): Boolean =
        request.startedAttestable && (seal == null || !request.promisesSeal || session?.ownsTurn(request.place) != true)

    private fun cleared(request: SendRequest, context: TeeContext?, pending: Boolean): SendDecision {
        val seal = Protection.Sealed.of(context)
        if (request.promisesSeal && seal == null) return refuse(SendRefusal.Reason.NoSeal)
        if (wentPlain(request, seal)) return refuse(SendRefusal.Reason.NoLongerEncrypted)
        val protection = seal ?: Protection.OnDevice.of(request.place) ?: Protection.Plain.of(request) ?: return refuse(SendRefusal.Reason.NoSeal)
        return SendDecision.Send(SendClearance(this, request, pending,
            SendPermit(request.place, request.apiKey, protection, ageAnswered = session?.ageAccepted(pending) == true)))
    }

    internal fun titleStop(request: SendRequest): SendRefusal.Reason? {
        if (!now.tapStands()) return SendRefusal.Reason.PlaceChanged
        val s = session ?: return null
        return when {
            !s.ownsTurn(request.place) -> SendRefusal.Reason.PlaceChanged
            s.signatureHold != null -> SendRefusal.Reason.HeldForSignature
            s.sendPolicy != TrustSendPolicy.ALLOW -> SendRefusal.Reason.ChecksChanged
            s.sendPending -> SendRefusal.Reason.StillRunning
            s.heldRecordExpired || s.heldRecordPinRefused -> SendRefusal.Reason.ChecksChanged
            else -> null
        }
    }
}

class SendClearance internal constructor(private val gate: SendGate, val request: SendRequest, val pending: Boolean, private val first: SendPermit) {
    private val session get() = gate.session
    private val now get() = gate.now
    private val place get() = request.place
    private val isTitle get() = request.asker == Asker.TITLE

    val sealed: Boolean get() = first.seal != null

    fun beforeFirst(): RequestDecision = if (isTitle) titleAgain(null) else lastGate(first, SendRefusal.Moment.BEFORE_FIRST)

    suspend fun beforeNext(permit: SendPermit): RequestDecision {
        if (isTitle) return titleAgain(permit)
        val s = owned()
        val seal = permit.seal
        if (seal == null || s == null || s.attestation === seal.context.attestation) {
            running(permit)?.let { return RequestDecision.Stop(it) }
            return RequestDecision.Go(permit)
        }
        s.settleVerifiers(waitingUpToMs = s.verifierSettleTimeoutMs)
        val moved = movedToTheSessionsRecord(permit, seal)
        running(moved ?: permit)?.let { return RequestDecision.Stop(it) }
        if (moved == null || s.sendPending || s.sendPolicy != TrustSendPolicy.ALLOW || !sameKeyService(moved, permit))
            return stop(SendRefusal.Reason.ChecksChanged, SendRefusal.Moment.BETWEEN_REQUESTS)
        return RequestDecision.Go(moved)
    }

    private fun movedToTheSessionsRecord(permit: SendPermit, seal: Protection.Sealed): SendPermit? {
        val fresh = Protection.Sealed.of(owned()?.freshTeeContext(seal.context)) ?: return null
        return SendPermit(place, permit.apiKey, fresh, ageAnswered = false)
    }

    suspend fun beforeRetry(permit: SendPermit): RequestDecision {
        val moment = SendRefusal.Moment.BEFORE_RETRY
        owned()?.takeIf { permit.seal != null }?.let { s ->
            s.refreshAttestationIfStale()
            if (s.e2eeKey(waitingUpToMs = 15_000) != null) s.settleVerifiers(waitingUpToMs = s.verifierSettleTimeoutMs)
        }
        if (!now.stillPicked()) return stop(SendRefusal.Reason.PlaceChanged, moment)
        val read = lastGate(permit, moment)
        if (read is RequestDecision.Go && sameKeyService(read.permit, permit)) return read
        return stop(running(permit)?.reason?.takeIf { it != SendRefusal.Reason.ChecksChanged } ?: SendRefusal.Reason.ChecksChanged, moment)
    }

    fun atTheConnection(permit: SendPermit, earlier: Boolean, trying: Boolean): SendRefusal? = when {
        isTitle -> beforeItLeaves(permit)
        trying -> running(permit) ?: stopsATry(permit)
        earlier -> running(permit)
        anotherPlacePicked && now.tapStands() ->
            if (running(permit) == null) null else SendRefusal(SendRefusal.Reason.ChecksChanged, SendRefusal.Moment.BEFORE_FIRST)
        else -> beforeItLeaves(permit)
    }

    private val anotherPlacePicked: Boolean get() = session?.ownsTurn(place) == false

    fun beforeItLeaves(permit: SendPermit): SendRefusal? {
        val reason = if (isTitle) stopsATitle(permit) else stopsNow(permit, permit.seal, permit.ageAnswered)
        return reason?.let { SendRefusal(it, SendRefusal.Moment.BEFORE_FIRST) }
    }

    private fun stopsATitle(permit: SendPermit): SendRefusal.Reason? {
        gate.titleStop(request)?.let { return it }
        val sealsToItsRecord = session?.canSeal == true && session?.attestation === permit.seal?.context?.attestation
        return if (sealsToItsRecord) null else SendRefusal.Reason.ChecksChanged
    }

    fun stopsATry(permit: SendPermit): SendRefusal? = beforeItLeaves(permit)?.let { SendRefusal(SendRefusal.Reason.ChecksChanged, SendRefusal.Moment.BEFORE_RETRY) }

    fun running(permit: SendPermit): SendRefusal? = stopsRunning(permit)?.let { SendRefusal(it, SendRefusal.Moment.BETWEEN_REQUESTS) }

    private fun stopsRunning(permit: SendPermit): SendRefusal.Reason? {
        if (isTitle) return null
        if (!now.addressStands()) return SendRefusal.Reason.PlaceChanged
        val record = permit.seal?.context?.attestation
        val s = owned()
        if (s == null) {
            val pastItsHour = record != null && !permit.ageAnswered && session?.recordExpired(record) == true
            return if (pastItsHour) SendRefusal.Reason.ChecksChanged else null
        }
        return when {
            s.degradeIsHardFailure -> SendRefusal.Reason.HardFailure(s.e2eeDegradedReason, s.blockFraming)
            record == null -> null
            s.keyRejectedAsks -> SendRefusal.Reason.KeyRejected
            s.heldRecordPinRefused || (s.heldRecordExpired && !permit.ageAnswered) || s.attestation !== record -> SendRefusal.Reason.ChecksChanged
            else -> null
        }
    }

    private fun lastGate(permit: SendPermit, moment: SendRefusal.Moment): RequestDecision {
        val was = permit.seal
        if (moment == SendRefusal.Moment.BEFORE_FIRST) stopsNow(permit, was, permit.ageAnswered)?.let { return stop(it, moment) }
        val fresh = owned()?.freshTeeContext(was?.context)
        val seal = Protection.Sealed.of(fresh)
        val answered = permit.ageAnswered && fresh?.attestation === was?.context?.attestation
        val next = if (seal == null) permit else SendPermit(place, permit.apiKey, seal, answered)
        return stopsNow(next, seal, answered)?.let { stop(it, moment) } ?: RequestDecision.Go(next)
    }

    private fun stopsNow(permit: SendPermit, seal: Protection.Sealed?, ageAnswered: Boolean): SendRefusal.Reason? {
        if (!now.tapStands()) return SendRefusal.Reason.PlaceChanged
        val s = owned()?.takeIf { now.addressPicked() == place.endpoint }
        if ((request.startedAttestable || permit.seal != null) && (s == null || !request.promisesSeal)) return SendRefusal.Reason.PlaceChanged
        if (s != null) {
            if (seal != null && s.attestation !== seal.context.attestation) return SendRefusal.Reason.ChecksChanged
            if (s.heldRecordExpired && !ageAnswered) return SendRefusal.Reason.ChecksChanged
            val sinceTheGate = s.sendPending
            val confirmed = s.hasConfirmed(sinceTheGate) && (!sinceTheGate || pending)
            when (val reading = SendGate.read(s.sendPolicy, confirmed, sinceTheGate, sealed = seal != null, soft = false, framing = s.blockFraming)) {
                SendGate.Reading.Clear -> Unit
                SendGate.Reading.Ask -> return SendGate.unanswered(s.sendPolicy)
                is SendGate.Reading.Refuse -> return reading.reason
            }
        }
        return SendRefusal.Reason.NoSeal.takeIf { (request.promisesSeal && seal == null) || (seal != null) != sealed }
    }

    private fun titleAgain(permit: SendPermit?): RequestDecision = when (val again = gate.decideNow(request)) {
        is SendDecision.Send -> RequestDecision.Go(permit?.takeIf { it.seal?.context?.attestation === again.clearance.first.seal?.context?.attestation } ?: again.clearance.first)
        is SendDecision.Refuse -> RequestDecision.Stop(again.refusal)
        is SendDecision.Ask -> RequestDecision.Stop(again.question.unanswered)
    }

    private fun owned(): ConfidentialSession? = session?.takeIf { it.ownsTurn(place) }
    private fun sameKeyService(a: SendPermit, b: SendPermit) = a.seal?.context?.attestation?.keyService == b.seal?.context?.attestation?.keyService
    private fun stop(reason: SendRefusal.Reason, moment: SendRefusal.Moment) = RequestDecision.Stop(SendRefusal(reason, moment))
}
