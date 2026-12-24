package forage.app.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.AllInclusive
import forage.core.profile.ProfileRef
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.Checkbox
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import forage.app.AppModel
import forage.app.ProfileDialog

/**
 * The taste on screen at the bottom of the sidebar; click to switch tastes, make or change one,
 * or open the private vault. A taste is a profile: its own likes, topics and Discover; the library
 * is shared, and Everything holds every like.
 */
@Composable
fun ProfileSwitcher(model: AppModel) {
    val c = MaterialTheme.colorScheme
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(if (model.profileMenuOpen) c.surfaceContainerHigh else Color.Transparent)
                .clickable { model.profileMenuOpen = true }
                .pointerHoverIcon(PointerIcon.Hand)
                .padding(horizontal = 6.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TasteBadge(model.profile, size = 36)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(model.profile.shownName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Taste · ${model.profileSize} liked", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 1)
            }
            Icon(Icons.Outlined.UnfoldMore, contentDescription = "Switch taste", tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(expanded = model.profileMenuOpen, onDismissRequest = { model.profileMenuOpen = false }, modifier = Modifier.widthIn(min = 280.dp, max = 340.dp)) {
            Text(
                "Tastes",
                style = MaterialTheme.typography.labelMedium,
                color = c.onSurfaceVariant,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp),
            )
            Text(
                "Each has its own likes and Discover; Everything has every like. Your library is shared.",
                style = MaterialTheme.typography.bodySmall,
                color = c.onSurfaceVariant,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 6.dp),
            )
            for ((ref, size) in model.profileList) {
                val current = ref.same(model.profile)
                DropdownMenuItem(
                    leadingIcon = { TasteBadge(ref, size = 28) },
                    text = {
                        Column {
                            Text(ref.shownName, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("$size liked", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                        }
                    },
                    trailingIcon = { if (current) Icon(Icons.Filled.Check, contentDescription = "Current", tint = c.primary) },
                    onClick = { model.switchProfile(ref) },
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                text = { Text("New taste…") },
                onClick = { model.profileMenuOpen = false; model.profileDialog = ProfileDialog.NEW },
            )
            DropdownMenuItem(
                leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                text = { Text(if (model.profile.isEverything) "Give Everything an emoji…" else "Edit ${model.profile.shownName}…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                onClick = { model.profileMenuOpen = false; model.profileDialog = ProfileDialog.EDIT },
            )
            if (!model.profile.isEverything && model.profileList.size > 1) {
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                    text = { Text("Delete ${model.profile.shownName}…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { model.profileMenuOpen = false; model.profileDialog = ProfileDialog.DELETE },
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            if (model.isPrivate) {
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                    text = { Text("Lock private vault") },
                    onClick = { model.profileMenuOpen = false; model.onLock?.invoke() },
                )
            } else if (model.offersPrivateVault) {
                // Always shown, whether or not a private vault exists, so the menu never gives one away.
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                    text = { Text("Private profiles…") },
                    onClick = { model.profileMenuOpen = false; model.privateError = null; model.profileDialog = ProfileDialog.PRIVATE },
                )
            }
        }
    }
    ProfileDialogs(model)
}

/** A taste's emoji in a circle, else its first letter. */
@Composable
fun TasteBadge(taste: ProfileRef, size: Int) {
    val c = MaterialTheme.colorScheme
    val emoji = taste.emoji?.takeIf { it.isNotBlank() }
    // An emoji brings its own colours: a quiet circle behind it, not the accent's.
    Box(Modifier.size(size.dp).clip(CircleShape).background(if (emoji != null) c.surfaceContainerHighest else c.primaryContainer), contentAlignment = Alignment.Center) {
        // Everything without an emoji: the sign for "all".
        if (emoji == null && taste.isEverything) {
            Icon(Icons.Outlined.AllInclusive, contentDescription = null, tint = c.onPrimaryContainer, modifier = Modifier.size((size * 0.55f).dp))
            return@Box
        }
        Text(
            emoji ?: taste.shownName.take(1).uppercase(),
            style = when {
                emoji != null -> if (size >= 36) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
                size >= 36 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.labelLarge
            },
            color = c.onPrimaryContainer,
        )
    }
}

/** Emoji to choose from for a taste; any other can be typed. */
private val TASTE_EMOJI = listOf(
    "🎓", "📚", "🔬", "🧠", "💻", "🤖", "🛠️", "🪚", "🚗", "✈️", "🚀", "🌍",
    "🗺️", "🏛️", "🍳", "🍰", "☕", "🌱", "🐾", "🧘", "💪", "⚽", "🏔️", "🎣",
    "🎮", "🎲", "🎬", "📺", "🎵", "🎸", "🎨", "📷", "😂", "🎭", "🌙", "🔥",
    "❤️", "⭐", "💡", "🧸", "👶", "🎄",
)

/** A taste's name and emoji, for a new taste or the one on screen. */
@Composable
private fun TasteFields(
    name: String, onName: ((String) -> Unit)?, emoji: String?, onEmoji: (String?) -> Unit, problem: String?, submit: () -> Unit,
) {
    Column {
        if (onName != null) {
            OutlinedTextField(
                value = name,
                onValueChange = onName,
                label = { Text("Name") },
                placeholder = { Text("Learning, Cooking, Evening…") },
                singleLine = true,
                isError = problem != null,
                supportingText = problem?.let { { Text(it) } },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { submit() }),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val c = MaterialTheme.colorScheme
        Row(Modifier.padding(top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Emoji", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            // Any other emoji, typed (or from the keyboard's emoji): the first one counts.
            var typed by remember { mutableStateOf(emoji?.takeIf { it !in TASTE_EMOJI } ?: "") }
            OutlinedTextField(
                value = typed,
                onValueChange = { text ->
                    val first = firstSymbol(text)
                    typed = first
                    if (first.isNotEmpty()) onEmoji(first)
                },
                placeholder = { Text("Another", style = MaterialTheme.typography.bodySmall) },
                singleLine = true,
                textStyle = MaterialTheme.typography.titleMedium,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.width(120.dp),
            )
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (e in listOf<String?>(null) + TASTE_EMOJI) {
                val chosen = e == emoji
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(if (chosen) c.surfaceContainerHighest else c.surfaceContainerLow)
                        .border(2.dp, if (chosen) c.primary else Color.Transparent, CircleShape)
                        .clickable { onEmoji(e) }.pointerHoverIcon(PointerIcon.Hand),
                    contentAlignment = Alignment.Center,
                ) {
                    if (e == null) Text("–", color = c.onSurfaceVariant) else Text(e, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun ProfileDialogs(model: AppModel) {
    when (model.profileDialog) {
        ProfileDialog.NEW -> NewProfileDialog(model)
        ProfileDialog.EDIT -> EditTasteDialog(model)
        ProfileDialog.DELETE -> AlertDialog(
            onDismissRequest = { model.profileDialog = null },
            icon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
            title = { Text("Delete ${model.profile.label}?") },
            text = {
                Text(
                    "Its topics, pins, \"not interested\" and recommendations go; its ${model.profileSize} likes stay in Everything. " +
                        "Your library, watch history and watch later queue are shared and stay as they are."
                )
            },
            confirmButton = { TextButton(onClick = model::deleteProfile) { Text("Delete taste", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { model.profileDialog = null }) { Text("Keep it") } },
        )
        ProfileDialog.PRIVATE -> PrivateVaultDialog(model)
        null -> {}
    }
}

@Composable
private fun NewProfileDialog(model: AppModel) {
    var name by remember { mutableStateOf("") }
    var emoji by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val create = { problem = model.createProfile(name, emoji) }
    AlertDialog(
        onDismissRequest = model::cancelNewTaste,
        icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
        title = { Text("New taste") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "A taste has its own likes, topics and Discover, like \"Learning\" or \"Evening\": what you like in it doesn't " +
                        "pull the others' recommendations its way. Everything still has every like, and the library is shared. " +
                        if (model.newTasteHasLikes) "It starts with the video you're on." else "Quicker: Your taste can make one from a topic.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 16.dp),
                )
                TasteFields(name, { name = it; problem = null }, emoji, { emoji = it }, problem, create)
            }
        },
        confirmButton = { TextButton(onClick = { create() }) { Text("Create") } },
        dismissButton = { TextButton(onClick = model::cancelNewTaste) { Text("Cancel") } },
    )
}

/** The taste on screen's name and emoji (Everything's emoji only). */
@Composable
private fun EditTasteDialog(model: AppModel) {
    val taste = model.profile
    var name by remember { mutableStateOf(taste.name) }
    var emoji by remember { mutableStateOf(taste.emoji) }
    var problem by remember { mutableStateOf<String?>(null) }
    val save = { problem = model.editTaste(name, emoji) }
    AlertDialog(
        onDismissRequest = { model.profileDialog = null },
        icon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
        title = { Text(if (taste.isEverything) "Everything" else "Edit ${taste.shownName}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TasteFields(name, if (taste.isEverything) null else { v -> name = v; problem = null }, emoji, { emoji = it }, problem, save)
            }
        },
        confirmButton = { TextButton(onClick = { save() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { model.profileDialog = null }) { Text("Cancel") } },
    )
}

/**
 * Unlocks the private vault, or creates one. It never says whether a vault exists: a wrong PIN
 * and no vault at all get the same answer.
 */
@Composable
private fun PrivateVaultDialog(model: AppModel) {
    var creating by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    val shownProblem = problem ?: model.privateError
    // Unlocking with a fingerprint, where the device has one: once switched on, by ticking the box below.
    val fingerprint = model.platform.fingerprint
    val withFingerprint = !creating && fingerprint?.enabled == true
    var rememberFingerprint by remember { mutableStateOf(false) }
    val submit = {
        problem = when {
            pin.isEmpty() -> "Enter your PIN or passphrase"
            creating && pin.length < 6 -> "Use at least 6 characters; a few words are best"
            creating && pin != repeat -> "The two entries don't match"
            else -> null
        }
        if (problem == null) {
            model.unlockPrivate(pin.toCharArray(), create = creating, rememberFingerprint = rememberFingerprint)
            pin = ""
            repeat = ""
        }
    }
    // Set up for this vault: the fingerprint prompt comes at once, the PIN still there below it.
    LaunchedEffect(withFingerprint) { if (withFingerprint) model.unlockWithFingerprint() }
    // Ready to type as it opens (not under the fingerprint prompt, where a keyboard would only be in the way).
    val focus = remember { FocusRequester() }
    LaunchedEffect(creating) {
        if (withFingerprint) return@LaunchedEffect
        // The dialog's field is there a frame or two after the dialog: asked again until it takes.
        repeat(20) {
            kotlinx.coroutines.delay(25)
            // False (or, before the field is there, an exception) until it takes.
            if (runCatching { focus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    AlertDialog(
        onDismissRequest = { if (!model.privateBusy) { model.profileDialog = null; model.pendingVaultLink = null } },
        icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        title = { Text(if (creating) "Create a private vault" else "Private profiles") },
        text = {
            Column(Modifier.widthIn(max = 460.dp)) {
                Text(
                    if (creating) {
                        "A private vault is separate from everything else in Forage: its own library, profiles and " +
                            "recommendations, stored encrypted. Until you unlock it, nothing about it shows anywhere.\n\n" +
                            "There's no way to recover a forgotten PIN, not even for you. Prefer a few words over a short " +
                            "number: someone with the file could try short PINs one by one."
                    } else {
                        // Opened for a link of the vault's site: it opens in the vault once unlocked.
                        (if (model.pendingVaultLink != null) "The link opens in your private vault. " else "") +
                            if (withFingerprint) "Use your fingerprint, or enter the PIN or passphrase of your private vault."
                            else "Enter the PIN or passphrase of your private vault."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 16.dp),
                )
                SecretField(pin, if (creating) "New PIN or passphrase" else "PIN or passphrase", shownProblem.takeIf { !creating }, submit, Modifier.focusRequester(focus)) {
                    pin = it; problem = null; model.privateError = null
                }
                if (creating) {
                    Spacer(Modifier.height(10.dp))
                    SecretField(repeat, "Repeat it", shownProblem, submit) { repeat = it; problem = null }
                }
                if (withFingerprint) {
                    TextButton(onClick = model::unlockWithFingerprint, enabled = !model.privateBusy, modifier = Modifier.padding(top = 4.dp)) {
                        Icon(Icons.Outlined.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Use fingerprint")
                    }
                } else if (fingerprint?.available == true) {
                    // Switched on by choice: once on, the dialog shows a vault exists on this device.
                    Row(
                        Modifier.padding(top = 8.dp).clip(RoundedCornerShape(10.dp)).clickable { rememberFingerprint = !rememberFingerprint }.padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = rememberFingerprint, onCheckedChange = { rememberFingerprint = it })
                        Text("Unlock with fingerprint next time", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (model.privateBusy) {
                    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Unlocking… this takes a moment on purpose", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (!creating) {
                    TextButton(
                        onClick = { creating = true; problem = null; model.privateError = null },
                        modifier = Modifier.padding(top = 8.dp),
                    ) { Text("Create a private vault…") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }, enabled = !model.privateBusy) { Text(if (creating) "Create" else "Unlock") }
        },
        dismissButton = {
            TextButton(onClick = { if (creating) creating = false else { model.profileDialog = null; model.pendingVaultLink = null } }, enabled = !model.privateBusy) {
                Text(if (creating) "Back" else "Cancel")
            }
        },
    )
}

@Composable
private fun SecretField(value: String, label: String, problem: String?, onSubmit: () -> Unit, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        isError = problem != null,
        supportingText = problem?.let { { Text(it) } },
        shape = RoundedCornerShape(12.dp),
        // A phone's keyboard: no suggestions, and its Done key unlocks.
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        // Either Enter key: the main one and the number pad's.
        modifier = modifier.fillMaxWidth().onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) { onSubmit(); true } else false
        },
    )
}

/**
 * The first symbol of [text] as people see it: an emoji can be several characters (a flag, a skin
 * tone, a family, the variation selector after ✈).
 */
internal fun firstSymbol(text: String): String {
    if (text.isEmpty()) return ""
    val breaks = java.text.BreakIterator.getCharacterInstance()
    breaks.setText(text)
    val end = breaks.next().takeIf { it != java.text.BreakIterator.DONE } ?: text.length
    return text.substring(0, end).trim()
}
