// ports: teemoon/Views/Settings/PlacesKeysViews.swift (iOS v1.3.0) — REBUILD in Compose (PlaceManageRow's title/subtitle rule). One page since
//        2026-12-26 (PlacesKeysScreen): the hub and its two lists are gone
//        teemoon/Views/Settings/CloudKeyProviderPickerView.swift (iOS v1.3.0; CloudKeyProviderPickerScreen)
package ai.teemoon.app

import ai.teemoon.providers.KeyPaste
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.Provider
import ai.teemoon.providers.FirstRunScreensCopy
import ai.teemoon.providers.WhereLocality
import ai.teemoon.providers.WhereProviderPresentation
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.unit.Dp
import java.net.URI

// MARK: - Pure (PlaceManageRow)

fun placeManageTitle(provider: Provider): String = WhereProviderPresentation.canonicalName(provider)

/**
 * The rows' titles on one page: [placeManageTitle], with the port added to every row that would otherwise read the same as
 * another (#211: two servers on one address showed two "10.0.2.2" rows). A title nobody else has is left alone.
 */
fun placeManageTitles(providers: List<Provider>): Map<String, String> {
    val titles = providers.associate { it.id to placeManageTitle(it) }
    val repeated = titles.values.groupingBy { it.lowercase() }.eachCount().filterValues { it > 1 }.keys
    return providers.associate { p ->
        val t = titles.getValue(p.id)
        p.id to if (t.lowercase() !in repeated) t else placePort(p)?.let { "$t:$it" } ?: t
    }
}

private fun placePort(provider: Provider): Int? = runCatching { URI(provider.endpoint.trim()) }.getOrNull()?.let { u ->
    if (u.port != -1) u.port else when (u.scheme?.lowercase()) { "https" -> 443; "http" -> 80; else -> null }
}

/** "ollama · 2 models · key set" — kind (home) or host (cloud), the equipped count, the key state when a key is required. */
fun placeManageSubtitle(provider: Provider, storedKind: LocalServerKind?, hasKey: Boolean): String? {
    val modelCount = provider.equipped.size.let { n -> if (n == 0) "no models" else if (n == 1) "1 model" else "$n models" }
    val keyState = if (provider.requiresAPIKey) (if (hasKey) "key set" else "needs key") else null
    return when (WhereLocality.of(provider)) {
        WhereLocality.PHONE -> WhereProviderPresentation.placeCaption(provider)
        WhereLocality.HOME -> {
            val kind = when (storedKind) { LocalServerKind.OLLAMA -> "ollama"; LocalServerKind.LM_STUDIO -> "lm studio"; LocalServerKind.UNKNOWN -> "openai-compatible"; null -> null }
            listOfNotNull(kind, modelCount, keyState).joinToString(" · ")
        }
        WhereLocality.CLOUD -> {
            val host = provider.openAIBaseUrl?.let { runCatching { URI(it).host }.getOrNull() }?.lowercase()
            listOfNotNull(host, modelCount, keyState).joinToString(" · ")
        }
    }
}

fun deleteMessage(provider: Provider): String =
    if (provider.requiresAPIKey) "this removes the setup and its api key. you'll have to paste the key again to use it." else "this removes the setup. you can add it again later."

// MARK: - Pure (CloudKeyProviderPicker)

/**
 * One offered row on "add cloud key". `presetCaption` rather than the add
 * form's longer `presetDescription`, and the e2ee tag straight off the
 * preset's capabilities — the UI never composes trust language (§9.5).
 */
data class CloudKeyPickerRow(val presetName: String, val title: String, val caption: String?, val showsE2EE: Boolean)

object CloudKeyPicker {
    fun rows(presetsWithoutKey: List<Provider>): List<CloudKeyPickerRow> = presetsWithoutKey.map {
        CloudKeyPickerRow(
            presetName = it.name,
            title = it.name.lowercase(),
            caption = WhereProviderPresentation.presetCaption(it),
            showsE2EE = it.claimsEndToEndEncryption,
        )
    }

    /** Shown in place of the list when every preset is already set up — it names where to go instead, because "nothing here" on its own reads as a failure. */
    const val NOTHING_LEFT = "every provider here already has a key — change one from its own row in places & keys."
}

// MARK: - Screens

@Composable private fun Page(title: String, onBack: () -> Unit, topInset: Dp = 35.dp, content: @Composable ColumnScope.() -> Unit) =
    // #35 V2: the places hub opened from the two-column settings list draws no "‹" (LocalSettingsColumnRoot)
    GroupedPage(header = { NavBar(title, leading = { if (!LocalSettingsColumnRoot.current) BackButton(onBack) }) }, topInset = topInset) { content() }

/**
 * Everything a chat can run on, on one page (the maintainer, 2026-12-26): the paste card, the way to one provider's form, the cloud setups,
 * the computers. It was a hub with a page behind each of its two rows, and a key was four taps in. [cloud] and [home] are the saved setups; with
 * no cloud one its section is not there.
 */
@Composable
fun PlacesKeysScreen(
    cloud: List<Provider>, home: List<Provider>, subtitle: (Provider) -> String?,
    onFound: (KeyPaste.Layout) -> Unit, onPickProvider: () -> Unit, onConnectComputer: () -> Unit,
    onEdit: (String) -> Unit, onDelete: (String) -> Unit, onBack: () -> Unit,
    /** Whether the host still shows this page ([KeyPasteCard]). */
    isShown: () -> Boolean = { true },
    /** Whether a back gesture has the page under its finger ([KeyPasteCard]): nothing opens until it is let go. */
    held: () -> Boolean = { false },
) {
    var pendingDelete by remember { mutableStateOf<Provider?>(null) }
    val titles = placeManageTitles(cloud) + placeManageTitles(home)
    val pasting = remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // drawn while it slides away under the page a paste opened: a tap then opens no second one
    fun open(page: () -> Unit) { if (isShown() && !held()) page() }
    Page("places & keys", onBack, topInset = LABEL_FIRST_INSET) {
        KeyPasteCard(onFound, isShown = { isShown() && pendingDelete == null }, held = held, reading = pasting)   // nothing lands under the question
        InsetGroup(Modifier.padding(top = 16.dp)) {
            InsetRow(FirstRunScreensCopy.PICK_INSTEAD, subtitle = FirstRunScreensCopy.PICK_INSTEAD_CAPTION, onClick = { open(onPickProvider) }, chevron = true, titleMaxLines = 2, modifier = Modifier.testTag("places.pickProvider"))
        }
        if (cloud.isNotEmpty()) {
            SectionLabel("cloud keys", modifier = Modifier.semantics { heading() })
            InsetGroup { cloud.forEach { p -> PlaceRow(titles.getValue(p.id), subtitle(p), onEdit = { open { onEdit(p.id) } }, onDelete = { open { pendingDelete = p } }, allowsMenu = { pasting.value == null && isShown() && !held() }) } }
        }
        SectionLabel("home machines", modifier = Modifier.semantics { heading() })
        InsetGroup {
            home.forEach { p -> PlaceRow(titles.getValue(p.id), subtitle(p), onEdit = { open { onEdit(p.id) } }, onDelete = { open { pendingDelete = p } }, allowsMenu = { pasting.value == null && isShown() && !held() }) }
            InsetRow("connect a computer", onClick = { open(onConnectComputer) }, chevron = true, titleMaxLines = 2)
        }
    }
    pendingDelete?.let { p ->
        AlertFor(placeDeleteAlert(titles.getValue(p.id), deleteMessage(p), onDelete = { onDelete(p.id); pendingDelete = null }, onKeep = { pendingDelete = null }))
    }
}

/**
 * A saved setup: a tap opens its form; delete is the trailing swipe, as on iOS, and the row's long-press menu as well. CONFIRMED either
 * way — the Swift's note: this destroyed a setup and its Keychain entry on one careless thumb, while the same action in Where sat behind a
 * long press AND an alert. While a paste is being read a long press opens no menu ([allowsMenu]): the found page would come up under it.
 */
@Composable
private fun PlaceRow(title: String, subtitle: String?, onEdit: () -> Unit, onDelete: () -> Unit, allowsMenu: () -> Boolean) {
    var open by remember { mutableStateOf(false) }
    TrailingSwipe("delete", onDelete) { Box {
        InsetRow(title.lowercase(), subtitle = subtitle?.lowercase(), onClick = onEdit, onLongClick = { if (allowsMenu()) open = true }, chevron = true)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("delete", color = DestructiveInk.menu(TeemoonColors.palette)) }, onClick = { open = false; onDelete() })
        }
    } }
}

/**
 * Step one of "add cloud key": pick the provider. Step two is that provider's own key form — the same
 * AddEditProviderScreen the where sheet opens from its `get` rows.
 *
 * The two never share a screen. What this replaces was one form already filled in for a provider nobody had
 * chosen yet, so the first thing the user did on it was undo a choice they had not made.
 *
 * PUSHED, not presented as a sheet: the key form is the next step of this flow, and on iOS a sheet rising from
 * the bottom after a push from the side read as a different task. The host does the navigating; this screen only
 * says which was picked.
 */
@Composable
fun CloudKeyProviderPickerScreen(
    presetsWithoutKey: List<Provider>,
    onPickPreset: (String) -> Unit,
    onPickCustom: () -> Unit,
    onBack: () -> Unit,
    /** The paste card on top, as on places & keys; null when that page, which has it, pushed this one. */
    onFound: ((KeyPaste.Layout) -> Unit)?,
    /** Whether the host still shows this page ([KeyPasteCard]). */
    isShown: () -> Boolean = { true },
    /** Whether a back gesture has the page under its finger ([KeyPasteCard]). */
    held: () -> Boolean = { false },
) = Page("add cloud key", onBack, topInset = if (onFound != null) LABEL_FIRST_INSET else 12.dp) {
    if (onFound != null) {
        KeyPasteCard(onFound, isShown, held)
        SectionLabel(FirstRunScreensCopy.OR_PICK, modifier = Modifier.semantics { heading() })
    }
    val rows = CloudKeyPicker.rows(presetsWithoutKey)
    InsetGroup(dividerInset = 52.dp) {
        if (rows.isEmpty()) InsetRow(CloudKeyPicker.NOTHING_LEFT, titleColor = TeemoonColors.secondaryLabel, titleMaxLines = Int.MAX_VALUE)
        rows.forEach { row ->
            InsetRow(
                title = row.title, subtitle = row.caption, subtitleMaxLines = 4, titleWeight = FontWeight.SemiBold, titleMaxLines = 2,
                onClick = { if (isShown() && !held()) onPickPreset(row.presetName) },
                leading = { LocalityGlyph(WhereLocality.CLOUD, tint = rowIconTint()) },
                titleTags = if (row.showsE2EE) ({ E2EETag() }) else null,
                modifier = Modifier.testTag("cloudKey.preset.${row.presetName.lowercase()}"),
            )
        }
        InsetRow(
            title = FirstRunScreensCopy.CUSTOM_SERVER, subtitle = FirstRunScreensCopy.CUSTOM_CAPTION, subtitleMaxLines = 4, titleWeight = FontWeight.SemiBold, titleMaxLines = 2,
            onClick = { if (isShown() && !held()) onPickCustom() }, leading = { CodeGlyph(rowIconTint(), 20.dp) },   // not the computer: it is any server, anywhere
            modifier = Modifier.testTag("cloudKey.custom"),
        )
    }
}

/** Deleting a place, as data (AlertSpec): "delete" (red) above "keep"; outside tap or back keeps (pm 2026-12-09, match iOS: AlertFor, was Material's). */
internal fun placeDeleteAlert(title: String, message: String, onDelete: () -> Unit, onKeep: () -> Unit) =
    AlertSpec("delete $title?", message, listOf("delete" to onDelete, "keep" to onKeep), onDismiss = onKeep, destructive = setOf("delete"))
