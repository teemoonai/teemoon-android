// Android leads (the maintainer's pick, via pm, 2026-11-30; iOS ports the design from this file): renaming a chat from the chats list's row
// menu and from the chat title's long-press, one shared sheet. Built for production from the throwaway variants/120-title-rename
// (25e438ac). The words are final (the maintainer via pm, 2026-11-30); the rules it writes under are iOS docs/CHAT_TITLES.md (iOS, not yet public).
package ai.teemoon.app

import ai.teemoon.chat.ChatTitleSource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/** The words, final (the maintainer via pm, 2026-11-30): change them only with his go. */
object TitleCopy {
    const val SETTING = "generate chat titles"
    const val FOOTER = "after the first reply, the app asks your chosen model for a short title."
    const val RENAME = "rename"
    const val PLACEHOLDER = "chat name"
    const val CANCEL = "cancel"
    const val SAVE = "save"
    /** The row menu's other item: the list's existing delete (its confirm stays behind it). */
    const val DELETE = "delete"
}

/** What a save writes: the trimmed name, or no title when the field was cleared; the source is `manual` either way. */
data class RenameSaved(val title: String?, val source: ChatTitleSource = ChatTitleSource.MANUAL)

/**
 * The rename sheet's field. Save writes the trimmed name, or no title when the field is cleared, and the source is
 * manual either way (CHAT_TITLES.md "Storage": clearing keeps `manual`, so the chat shows the first-words rule and is never
 * auto-titled).
 */
class RenameState(initial: String?) {
    /**
     * The field opens on the name the chat shows, all of it selected (pm 2026-11-30: the platform's convention, so a small
     * edit is not a retype and typing replaces it outright). iOS builds it the same way.
     */
    var input by mutableStateOf(initial.orEmpty().let { TextFieldValue(it, TextRange(0, it.length)) })
    var text: String
        get() = input.text
        set(v) { input = TextFieldValue(v, TextRange(v.length)) }
    fun saved(): RenameSaved = RenameSaved(text.trim().ifEmpty { null })
}

/**
 * What the rename field opens on: the name the chat shows (ThreadListTitle, kit rowtitle: the stored name, else the first
 * user text), never a placeholder the app draws for no name ("untitled", "image") — those open the field empty.
 */
fun renameInitial(stored: String?, first: ai.teemoon.chat.ThreadFirstUser?): String? =
    ai.teemoon.chat.ThreadListTitle.text(stored, first)
        .takeUnless { it == ai.teemoon.chat.ThreadListTitle.UNTITLED || it == ai.teemoon.chat.ThreadListTitle.IMAGE_ONLY }

/** The rename sheet's body: a sheet header (cancel · rename · save) over one inset field. Static, so a snapshot can draw it. */
@Composable
fun RenameSheetContent(state: RenameState, onCancel: () -> Unit, onSave: () -> Unit, modifier: Modifier = Modifier,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null) {
    // the tag first: on one node the OUTER test tag wins, and the theme's pattern tags its node "theme.pattern" — set inside it,
    // a patterned theme's sheet had no tag (RenameSheetTagTest; the smoke tour on install e3019c72, 2026-11-30)
    Column(modifier.testTag("rename.sheet").fillMaxWidth().background(TeemoonColors.groupedBackground).themePattern(art = false).padding(top = 8.dp, bottom = 24.dp)) {
        NavBar(TitleCopy.RENAME,
            leading = { PillButton(TitleCopy.CANCEL, onCancel) },
            trailing = { PillButton(TitleCopy.SAVE, onSave) })
        Spacer(Modifier.height(16.dp))
        InsetGroup { InsetField(state.input, { state.input = it }, TitleCopy.PLACEHOLDER, modifier = Modifier.testTag("rename.field"), focusRequester = focusRequester) }
    }
}

/** The rename sheet as the app presents it: the app's own sheet (IosSheet), short, over a scrim. */
@Composable
fun RenameSheet(visible: Boolean, state: RenameState, onDismiss: () -> Unit, onSave: (RenameSaved) -> Unit) {
    IosSheet(visible = visible, tops = listOf(0.35f), onDismiss = onDismiss, grabber = true, containerColor = TeemoonColors.groupedBackground, traceLabel = "rename") {
        // the field takes focus as the sheet opens, so the keyboard comes up on the selected name and typing replaces it
        // (the platform's rename convention; selecting it all is only useful with the cursor in it)
        val focus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        androidx.compose.runtime.LaunchedEffect(Unit) {
            androidx.compose.runtime.withFrameNanos { }
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
        RenameSheetContent(state, onCancel = onDismiss, onSave = { onSave(state.saved()); onDismiss() }, focusRequester = focus)
    }
}

/** One menu row in the app's context-menu idiom (CopyContextMenu): the title leading, its glyph trailing. */
data class MenuRow(val title: String, val glyph: ImageVector, val color: Color? = null, val onClick: () -> Unit)

/** The menu surface drawn in place (a snapshot cannot draw a popup window): the same 250 dp, 14 dp-rounded card. */
@Composable
fun MenuCard(rows: List<MenuRow>, modifier: Modifier = Modifier) {
    Column(modifier.width(250.dp).shadow(12.dp, themeCorners(14.dp)).clip(themeCorners(14.dp)).background(TeemoonColors.secondaryBackground).padding(vertical = 8.dp)) {
        rows.forEach { r ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = r.onClick).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text(r.title, style = MaterialTheme.typography.bodyLarge, color = r.color ?: TeemoonColors.label)
                Icon(r.glyph, null, tint = r.color ?: TeemoonColors.label, modifier = Modifier.padding(start = 16.dp))
            }
        }
    }
}

/** The same rows as a real popup, for the screens. */
@Composable
fun RowsMenu(expanded: Boolean, onDismiss: () -> Unit, rows: List<MenuRow>, tag: String) {
    // a surface of its own: inside a poster panel it takes the screen's palette back (OnOwnSurface)
    OnOwnSurface {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, shape = themeCorners(14.dp), containerColor = TeemoonColors.secondaryBackground,
        modifier = Modifier.width(250.dp).testTag(tag)) {
        rows.forEach { r ->
            DropdownMenuItem(text = { Text(r.title, style = MaterialTheme.typography.bodyLarge, color = r.color ?: TeemoonColors.label) },
                trailingIcon = { Icon(r.glyph, null, tint = r.color ?: TeemoonColors.label) }, onClick = { onDismiss(); r.onClick() },
                contentPadding = PaddingValues(horizontal = 16.dp))
        }
    }
}
}

/** The chats list row's menu (long-press): rename, then the existing delete (red; its confirm stays behind it). */
@Composable
fun chatRowMenu(onRename: () -> Unit, onDelete: () -> Unit) = listOf(
    MenuRow(TitleCopy.RENAME, Icons.Filled.Edit, onClick = onRename),
    MenuRow(TitleCopy.DELETE, Icons.Filled.Delete, color = DestructiveInk.menu(TeemoonColors.palette), onClick = onDelete))

/** The chat title's menu (long-press on the title; a tap still opens the trust ladder). */
fun chatTitleMenu(onRename: () -> Unit) = listOf(MenuRow(TitleCopy.RENAME, Icons.Filled.Edit, onClick = onRename))
