// ports: teemoon/Views/Settings/AddEditProviderModel.swift @ iOS port pending (1.3) (#65: the save check shared by the key
//        form, "add several keys" and the fix-it card; iOS calls it SaveKeyProbe)
package ai.teemoon.providers

import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * ONE check of one key, with its own provider only (#65 rule: "never try one key against several providers"). The key
 * form's save check ([AddEditProviderModel.saveChecked], whose comment holds the measured reasons) lifted out so "add
 * several keys" (AddKeysModel) and the fix-it card (KeyFixModel) ask exactly what the form asks:
 * - near.ai: the attestation report for the setup's model, asked with the key of a gateway this app has verified and of nobody else
 *   ([NearKeyWire], the maintainer's rule, 2026-12-22; never /models: it is 200 for any key). No verified gateway: "not checked";
 * - OpenRouter: /auth/key (its /models is 200 for any key);
 * - everything else: `{base}/models` with the key; on a custom server an accepted list is followed by [wireKeyCheck] (#211).
 * NVIDIA is never checked: its /models passes every key and would claim a check that never happened. Brave Answers is
 * never checked by save: its only check is a paid search. Both are [checkable] false; callers say "not checked".
 * No chat completion is ever sent as a check: it is billable ([wireKeyCheck] posts `{}`: no model, no messages).
 */
object SaveKeyProbe {

    /** The endpoint reduced to an OpenAI-compatible base, as [AddEditProviderModel.normalisedBase] reduces a typed one. */
    fun base(endpoint: String): String? {
        val u = runCatching { URI(endpoint.trim()) }.getOrNull()?.takeIf { it.host != null } ?: return null
        return ServerApi.base(u.toString())
    }

    private fun preset(endpoint: String): Provider? =
        Provider.presets.firstOrNull { Provider.presetMatchKey(it.endpoint) == Provider.presetMatchKey(endpoint) }

    /** False where no check can say a key is wrong: NVIDIA (any key passes) and Brave Answers (a paid search). */
    fun checkable(endpoint: String): Boolean {
        val id = preset(endpoint)?.id
        if (id == Provider.nvidia.id || id == Provider.braveAnswers.id) return false
        return Provider.parsedHost(endpoint) != "integrate.api.nvidia.com"
    }

    /**
     * The verdict for [key] on [endpoint]. A thrown network error is UNCHECKED: offline says nothing about the key.
     * [base] is the normalised base the caller already holds (the form's [AddEditProviderModel.probeBaseURL]).
     */
    suspend fun check(
        base: String, endpoint: String, model: String, key: String, authHeaderName: String?, catalog: EndpointProbe.Catalog,
        /** The endpoint the setup saves with (its wire's path): what says whether this is a Messages setup. */
        wireEndpoint: String = endpoint,
        /** This key was refused at this address before: an answer that says nothing about it leaves it refused ([wireKeyCheck]). */
        refusedBefore: Boolean = false,
    ): AddEditProviderModel.SaveKeyCheck {
        val said = asked(base, endpoint, model, key, authHeaderName, catalog, wireEndpoint, refusedBefore)
        return if (refusedBefore && said == AddEditProviderModel.SaveKeyCheck.UNCHECKED) AddEditProviderModel.SaveKeyCheck.REJECTED else said
    }

    private suspend fun asked(base: String, endpoint: String, model: String, key: String, authHeaderName: String?, catalog: EndpointProbe.Catalog,
                              wireEndpoint: String, refusedBefore: Boolean): AddEditProviderModel.SaveKeyCheck {
        val host = Provider.parsedHost(endpoint)
        if (key.isNotBlank() && !CredentialHeaders.isSendable(key.trim(), endpoint)) return AddEditProviderModel.SaveKeyCheck.REJECTED   // nothing is asked with it
        return try {
            // A Messages setup's key is never checked as Bearer against near.ai's attestation report or the generic /models: it would vouch
            // for a header this wire never sends (1.2.2 security review, backlog #23). Per host (D3, the maintainer's process: pm's call,
            // 2026-12-18; review N2, matching iOS for OpenRouter):
            if (Provider.wireFormatOf(wireEndpoint) == Provider.WireFormat.ANTHROPIC_MESSAGES) when {
                // near.ai: its /v1/models answers any key. POST `{}` to the setup's own /v1/messages with its x-api-key, no redirects:
                // 401/403 reject, 400 accepts (no model, no messages: nothing billed), anything else (5xx, timeout, a 3xx) is unchecked.
                Provider.isNearAIHost(host) -> when (catalog.checkMessagesKey("$base/messages", AnthropicAdapter.headers(key))) {
                    401, 403 -> AddEditProviderModel.SaveKeyCheck.REJECTED
                    400 -> AddEditProviderModel.SaveKeyCheck.ACCEPTED
                    else -> AddEditProviderModel.SaveKeyCheck.UNCHECKED
                }
                // OpenRouter: the key is OpenRouter's key whichever wire reads it; Bearer to /api/v1/auth/key, as iOS checks it
                Provider.parsedHost(base) == "openrouter.ai" -> openRouter(key, catalog)
                // api.anthropic.com and any other Messages host: the list a Messages key reads, sent exactly as the catalogue sends it
                // (AnthropicAdapter): x-api-key and anthropic-version, never Bearer. 401/403 reject; 2xx accept; 402 saves with the warning.
                else -> when (EndpointModelCatalog.failureKind(catalog.checkKeyStatus(AnthropicAdapter.pageUrl(base, null), AnthropicAdapter.headers(key, base)), null, sentKey = true)) {
                    null -> if (checksWire(host)) wireKeyCheck(base, Provider.WireFormat.ANTHROPIC_MESSAGES, key, null, catalog, refusedBefore = refusedBefore)
                        else AddEditProviderModel.SaveKeyCheck.ACCEPTED
                    EndpointModelCatalog.FailureKind.UNAUTHORIZED -> AddEditProviderModel.SaveKeyCheck.REJECTED
                    EndpointModelCatalog.FailureKind.PAYMENT_REQUIRED -> AddEditProviderModel.SaveKeyCheck.NO_CREDIT
                    else -> AddEditProviderModel.SaveKeyCheck.UNCHECKED
                }
            }
            else if (Provider.isNearAIHost(host))
                when (catalog.checkAttestation(AddEditProviderModel.nearAttestationReportURL(base, model.trim()), mapOf("Authorization" to "Bearer $key"))) {
                    in 200..299 -> AddEditProviderModel.SaveKeyCheck.ACCEPTED
                    401, 403 -> AddEditProviderModel.SaveKeyCheck.REJECTED
                    402 -> AddEditProviderModel.SaveKeyCheck.NO_CREDIT
                    else -> AddEditProviderModel.SaveKeyCheck.UNCHECKED
                }
            else if (preset(endpoint)?.keyValidationEndpoint == ProviderKeyValidator.Endpoint.OPEN_ROUTER) openRouter(key, catalog)
            else when (val r = catalog.checkModels(base, key, authHeaderName?.trim()?.ifEmpty { null })) {
                is EndpointModelCatalog.ProbeResult.Connected ->
                    if (checksWire(host)) wireKeyCheck(base, Provider.WireFormat.OPENAI_CHAT, key, authHeaderName, catalog, refusedBefore = refusedBefore)
                    else AddEditProviderModel.SaveKeyCheck.ACCEPTED
                is EndpointModelCatalog.ProbeResult.Failed -> when (r.kind) {
                    EndpointModelCatalog.FailureKind.UNAUTHORIZED -> AddEditProviderModel.SaveKeyCheck.REJECTED
                    EndpointModelCatalog.FailureKind.PAYMENT_REQUIRED -> AddEditProviderModel.SaveKeyCheck.NO_CREDIT
                    else -> AddEditProviderModel.SaveKeyCheck.UNCHECKED
                }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { AddEditProviderModel.SaveKeyCheck.UNCHECKED }
    }

    /**
     * Whether an accepted list is followed by [wireKeyCheck]: a custom server only, no known provider (#211 hand check g). A
     * known provider has its own check above; its list is never "open" to a wrong key in a way this would fix.
     */
    fun checksWire(host: String?): Boolean =
        host != null && EndpointModelCatalog.Source.resolve(host) == EndpointModelCatalog.Source.GENERIC &&
            Provider.presets.none { Provider.parsedHost(it.endpoint) == host }

    /** What the address messages go to said about a key ([askWire]). */
    enum class WireAnswer {
        /** It read the request past the key: 2xx, or a 400 or 422 about something else. */
        TAKEN,
        /** The key is wrong: a 401, or a 400, 403 or 422 whose body names it ([EndpointModelCatalog.saysKeyIsBad]). */
        REFUSED,
        /** Any other 403: refused, and not said why. The key couldn't be checked. */
        UNSURE,
        /** Nothing about the key: no answer, a 404, a 5xx, a 3xx. */
        SILENT,
    }

    /**
     * #211 hand check g: a custom server whose model list is open to anyone answered "connected." for a wrong key, and the first
     * send met a 401. After the list accepted a typed key, POST `{}` once to the wire's own path (`…/chat/completions` or
     * `…/messages`) with exactly the headers a send carries, no redirects, the validator's short timeout ([EndpointProbe.Catalog.checkWireKey]).
     * No model and no messages, so nothing is generated or billed. A status alone is not enough: a gateway or a firewall answers 403 to a
     * right key too, and xAI's shape is a 400 for a wrong one (the send-path security review, 2026-12-23; iOS port pending (1.2.2)).
     */
    private suspend fun askWire(base: String, api: Provider.WireFormat, key: String, authHeaderName: String?, catalog: EndpointProbe.Catalog): WireAnswer {
        val headers: Map<String, String> = if (api == Provider.WireFormat.ANTHROPIC_MESSAGES) AnthropicAdapter.headers(key, base)
            else LinkedHashMap<String, String>().also { CredentialHeaders.attach(it, key, authHeaderName?.trim()?.ifEmpty { null }, base) }
        val (status, body) = try { catalog.checkWireKey(ServerApi.endpoint(base.trimEnd('/'), api), headers) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { return WireAnswer.SILENT }
        return when {
            status == 401 || (status in setOf(400, 403, 422) && EndpointModelCatalog.saysKeyIsBad(body)) -> WireAnswer.REFUSED
            status == 403 -> WireAnswer.UNSURE
            status in 200..299 || status == 400 || status == 422 -> WireAnswer.TAKEN
            else -> WireAnswer.SILENT
        }
    }

    /**
     * The verdict on [key] once a model list accepted it: [listed] is that answer, and it stands unless the send address says the key is
     * wrong, or refuses without saying why ("couldn't check": never connected). No key, nothing asked. [refusedBefore]: this address has
     * called this key wrong already, and only its taking the key ends that, never its silence.
     */
    suspend fun wireKeyCheck(
        base: String, api: Provider.WireFormat, key: String, authHeaderName: String?, catalog: EndpointProbe.Catalog,
        listed: AddEditProviderModel.SaveKeyCheck = AddEditProviderModel.SaveKeyCheck.ACCEPTED, refusedBefore: Boolean = false,
    ): AddEditProviderModel.SaveKeyCheck {
        val k = key.trim().ifEmpty { return listed }
        if (!CredentialHeaders.isSendable(k, base)) return AddEditProviderModel.SaveKeyCheck.REJECTED
        return when (askWire(base, api, k, authHeaderName, catalog)) {
            WireAnswer.REFUSED -> AddEditProviderModel.SaveKeyCheck.REJECTED
            WireAnswer.UNSURE -> if (refusedBefore) AddEditProviderModel.SaveKeyCheck.REJECTED else AddEditProviderModel.SaveKeyCheck.UNCHECKED
            WireAnswer.SILENT -> if (refusedBefore) AddEditProviderModel.SaveKeyCheck.REJECTED else listed
            WireAnswer.TAKEN -> listed
        }
    }

    private suspend fun openRouter(key: String, catalog: EndpointProbe.Catalog): AddEditProviderModel.SaveKeyCheck =
        when (catalog.validateKey(key, ProviderKeyValidator.Endpoint.OPEN_ROUTER)) {
            ProviderKeyValidator.ValidationResult.UNAUTHORIZED -> AddEditProviderModel.SaveKeyCheck.REJECTED
            ProviderKeyValidator.ValidationResult.SUCCESS -> AddEditProviderModel.SaveKeyCheck.ACCEPTED
            // #66: no credit saves with a warning, rather than silently saving a setup that 402s at the first send
            ProviderKeyValidator.ValidationResult.PAYMENT_REQUIRED -> AddEditProviderModel.SaveKeyCheck.NO_CREDIT
            ProviderKeyValidator.ValidationResult.RATE_LIMITED, ProviderKeyValidator.ValidationResult.OTHER_FAILURE -> AddEditProviderModel.SaveKeyCheck.UNCHECKED
        }

    /** A saved setup's check: its own endpoint, model and auth header (a saved endpoint carries its wire's path). */
    suspend fun check(provider: Provider, key: String, catalog: EndpointProbe.Catalog, refusedBefore: Boolean = false): AddEditProviderModel.SaveKeyCheck {
        val base = base(provider.endpoint) ?: return AddEditProviderModel.SaveKeyCheck.UNCHECKED
        return check(base, provider.endpoint, provider.model, key, provider.authHeaderName, catalog, refusedBefore = refusedBefore)
    }
}
