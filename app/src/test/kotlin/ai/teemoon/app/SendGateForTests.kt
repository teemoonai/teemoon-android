package ai.teemoon.app

import ai.teemoon.confidential.BlockFraming
import ai.teemoon.confidential.SendGate
import ai.teemoon.confidential.SendRefusal
import ai.teemoon.confidential.TrustSendPolicy

fun gateReads(policy: TrustSendPolicy, acceptedDegrade: Boolean, verdictsPending: Boolean, sealed: Boolean, framing: BlockFraming? = null): SendGate.Reading =
    SendGate.read(policy, acceptedDegrade, verdictsPending, sealed, soft = false, framing)

fun refusalAfterPrepare(policy: TrustSendPolicy, acceptedDegrade: Boolean, verdictsPending: Boolean, framing: BlockFraming? = null): String? =
    (gateReads(policy, acceptedDegrade, verdictsPending, sealed = false, framing) as? SendGate.Reading.Refuse)?.let { SendRefusalCopy.chat(it.reason, SendRefusal.Moment.BEFORE_FIRST) }
