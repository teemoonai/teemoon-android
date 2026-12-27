// ports: teemoon/Presentation/FirstRunCard.swift @ iOS port pending (1.3)
package ai.teemoon.app

import ai.teemoon.providers.CellularDownloadGate
import ai.teemoon.providers.DownloadNetwork
import ai.teemoon.providers.LocalModel
import ai.teemoon.providers.WhereGetPolicy
import java.util.Locale

/**
 * THE switch for the larger first-run redesign (#65): the empty chat's setup card, its download card, and holding a message
 * until a download finishes. Off since 1.2.2 (the maintainer's call, 2026-12-22: the 1.2.1 first-run flow, with its screens
 * improved); the code and its tests stay for a later release. Compile-time: off, no card is drawn, no message can become
 * held, and one an earlier beta held is never sent by itself (HeldSendMachine.mayHold).
 */
object FirstRunRedesign { const val ON = false }

/**
 * What the empty chat shows (#65 1a, 4a): the setup card, the download card, or nothing (the moon). The composable
 * draws this; it does not decide. See FirstRunCardTest. Copy is DRAFT, iOS's word for word ([FirstRunCopy]).
 */
object FirstRunCard {
    /** The active setup is a phone model whose weights are not on the phone yet. */
    data class Arriving(
        val model: LocalModel,
        /** null: no download is running (interrupted or never started). */
        val fraction: Double?,
        /** CellularDownloadGate.waitingLabel, for a wi-fi-only download parked on mobile data. */
        val waiting: String? = null,
    )

    data class Phone(
        val model: LocalModel,
        val alreadyHere: Boolean,
        /** Below the model's RAM floor: the shipped get row's warning, not a guided start. */
        val mayNotFit: Boolean,
    ) {
        val sizeLabel: String get() = model.sizeLabel.lowercase(Locale.US)
        val facts: List<String> get() = facts(sizeLabel)
        /** Only below the floor: the get row's caption, as the where sheet's get row writes it. */
        val caption: String? get() = if (mayNotFit) "${model.blurb.lowercase(Locale.US)} · may not fit in memory on this device" else null
        /** The caption in the warning colour (iOS WhereCaptionTone.attention), as the get row draws it. */
        val captionWarns: Boolean get() = mayNotFit

        companion object {
            fun facts(sizeLabel: String) = listOf("free", "$sizeLabel download", "the model runs on this phone, even offline")
        }
    }

    data class Download(val model: LocalModel, val fraction: Double?, val waiting: String?) {
        /** "gemma 4 e2b" — no engine suffix (the device catalogue's "· tensor" is the bundle's, not the model's name). */
        val name: String get() = model.displayName.substringBefore(" ·").trim().lowercase(Locale.US)
        val stopped: Boolean get() = fraction == null
        /** "37% · 0.9 of 2.4 gb". No time left: the downloader measures no rate (design note, friction 21). */
        val figures: String
            get() {
                val done = String.format(Locale.US, "%.1f", model.sizeMB * (fraction ?: 0.0) / 1024)
                val lead = waiting ?: "${((fraction ?: 0.0) * 100).toInt()}%"
                return "$lead · $done of ${model.sizeLabel.lowercase(Locale.US)}"
            }
    }

    sealed interface State {
        data object Hidden : State
        data class SetUp(val phone: Phone) : State
        data class Downloading(val download: Download) : State
    }

    /**
     * [catalog] is the DEVICE catalog (LocalModelCatalog.forDevice), as WhereGetPolicy.recommendedPhoneModel wants it: on a
     * Tensor phone the general file is the wrong offer.
     */
    fun state(
        hasSetups: Boolean, loadFailed: Boolean, arriving: Arriving?,
        catalog: List<LocalModel>, totalBytes: Long,
        /** [FirstRunRedesign.ON] in the app; the card's own tests turn it on. */
        enabled: Boolean,
        installed: (LocalModel) -> Boolean,
    ): State {
        if (!enabled) return State.Hidden
        if (arriving != null) return State.Downloading(Download(arriving.model, arriving.fraction, arriving.waiting))
        // A config that can't be read is not "nothing is set up": adding would be the wrong advice.
        if (hasSetups || loadFailed) return State.Hidden
        val model = catalog.firstOrNull() ?: return State.Hidden
        return State.SetUp(Phone(model, alreadyHere = installed(model),
            mayNotFit = WhereGetPolicy.recommendedPhoneModel(catalog = catalog, totalBytes = totalBytes) == null))
    }

    /** F2's key panel (#65 keys) never stacks under the setup card: an empty chat with the card up shows the card. */
    fun keyPanelShows(card: State, inThread: Boolean): Boolean = inThread || card == State.Hidden

    sealed interface Tap {
        /** The weights are here: equip and select, nothing to fetch. */
        data object Use : Tap
        data class Start(val network: DownloadNetwork) : Tap
        /** Ask inline, in the card. */
        data class Ask(val reason: CellularDownloadGate.Reason) : Tap
    }

    /** The phone row's one tap: the shipped gate, answered in the card instead of an alert. */
    fun tap(phone: Phone, pathIsExpensive: Boolean, pathIsConstrained: Boolean): Tap {
        if (phone.alreadyHere) return Tap.Use
        return when (val d = CellularDownloadGate.decision(pathIsExpensive, pathIsConstrained)) {
            is CellularDownloadGate.Decision.Download -> Tap.Start(d.network)
            is CellularDownloadGate.Decision.Ask -> Tap.Ask(d.reason)
        }
    }

    data class InlineAsk(
        val message: String,
        val downloadLabel: String,
        val waitLabel: String,
        val downloadNetwork: DownloadNetwork = DownloadNetwork.ANY,
        val waitNetwork: DownloadNetwork = DownloadNetwork.WIFI_ONLY,
    )

    fun inlineAsk(reason: CellularDownloadGate.Reason, model: LocalModel) = InlineAsk(
        message = CellularDownloadGate.message(reason, model),
        downloadLabel = if (reason == CellularDownloadGate.Reason.MOBILE_DATA) "download on mobile data (${model.sizeLabel.lowercase(Locale.US)})"
            else CellularDownloadChoice.DOWNLOAD_NOW.label,
        waitLabel = CellularDownloadChoice.WAIT_FOR_WIFI.label,
    )
}

/** The first-run and download cards' words (iOS FirstRunCopy, word for word), approved 2026-12-26; [use], [STOPPED] and [RESTART] are still drafts. A fact is one row, so it has no full stop. */
object FirstRunCopy {
    const val TITLE = "nothing is set up yet"
    const val BODY = "teemoon needs a model to reply. pick where it runs. you can change this later."
    const val PHONE = "on this phone"
    const val COMPUTER = "on your own computer"
    const val CLOUD = "in the cloud with your key"
    val COMPUTER_FACTS = listOf("needs Ollama, LM Studio, or llama.cpp", "teemoon sends messages only to that computer")
    val CLOUD_FACTS = listOf(
        "needs a provider account and API key",
        "the provider bills you and can read your messages, except with near.ai's secure models, which are end-to-end encrypted",
    )
    fun use(name: String) = "use $name — it's already on this phone"

    fun downloadingTitle(name: String) = "downloading $name"
    fun queueLine(name: String) = "$name is still downloading. send now and teemoon sends your message once the download finishes."
    const val ELSEWHERE = "use another model"
    const val STOPPED = "the download stopped."
    const val RESTART = "restart download"
}
