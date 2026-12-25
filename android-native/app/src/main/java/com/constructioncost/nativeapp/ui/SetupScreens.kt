package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.Money
import com.constructioncost.nativeapp.domain.ProjectInfo

// Parts of the setup and safety screens: Settings, Categories, Backup and restore, Recovery and the project sheet.
// They draw and ask; what is saved, restored or merged is still decided where it was.

/** The line icons of the setup boards, as written there (24 unit grid, round strokes). */
private val setupIcons = mapOf(
    "home" to listOf("M4 10.5L12 4l8 6.5V20h-5.5v-6h-5v6H4z"),
    "book" to listOf("M5 4h11a3 3 0 0 1 3 3v13H8a3 3 0 0 1-3-3z", "M9 9h6M9 13h6"),
    "bell" to listOf("M6 17V11a6 6 0 0 1 12 0v6l1.5 2h-15zM10 21h4"),
    "shield" to listOf("M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z", "M8.5 12l2.5 2.5 4.5-5"),
    "camera" to listOf("M4 8h3.5L9 5.5h6L16.5 8H20v11H4z", "M8.5 13a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0"),
    "folder" to listOf("M3.5 6.5h6l2 2.5h9v10h-17z"),
    "pen" to listOf("M4 20l1-4.5L16 4.5l3.5 3.5L8.5 19z"),
    "swap" to listOf("M4 9h15l-4-4M20 15H5l4 4"),
    "up" to listOf("M7 17L17 7M9 7h8v8"),
    "down" to listOf("M17 7L7 17M15 17H7V9"),
    "check" to listOf("M5 12.5l4.5 4.5L19 7.5"),
    "more" to listOf("M12 6v.01M12 12v.01M12 18v.01"))

@Composable
internal fun SetupIcon(name: String, modifier: Modifier = Modifier, size: Dp = 24.dp, tint: Color = WebColors.blue, strokeWidth: Float = 2f) {
    val paths = remember(name) { setupIcons.getValue(name).map { PathParser().parsePathString(it).toPath() } }
    Canvas(modifier.size(size)) {
        scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
            paths.forEach { drawPath(it, tint, style = Stroke(strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
        }
    }
}

@Composable
internal fun SetupHeading(text: String) {
    Text(text, Modifier.padding(start = 12.dp, top = 14.dp, bottom = 2.dp).semantics { heading() }, color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
}

@Composable
internal fun SetupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = Color.White) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp), content = content)
    }
}

/** One line of a setup card. A row without [click] only states something; a disabled one stays in the list but cannot be used. */
@Composable
internal fun SetupRow(title: String, subtitle: String = "", icon: String? = null, enabled: Boolean = true, divider: Boolean = true,
    modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = { WebIcon("chevron", Modifier.size(20.dp), WebColors.muted) }, state: String? = null, click: (() -> Unit)? = null) {
    Column(modifier) {
        if (divider) HorizontalDivider(color = WebColors.line)
        Row(Modifier.fillMaxWidth()
            .then(if (click == null) Modifier.semantics(mergeDescendants = true) {} else Modifier.clickable(enabled, role = Role.Button, onClick = click))
            // On the row that is pressed, so that it is read with the button.
            .then(if (state == null) Modifier else Modifier.semantics { stateDescription = state })
            .alpha(if (enabled) 1f else .5f).heightIn(min = 60.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (icon != null) SetupIcon(icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (subtitle.isNotBlank()) Text(subtitle, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
            trailing?.invoke()
        }
    }
}

/** Asks for the password of an encrypted backup that has already been chosen. The password lives only in this dialog. */
@Composable
internal fun RestorePasswordDialog(submit: (String) -> Unit, cancel: () -> Unit) {
    var password by remember { mutableStateOf("") }
    // Shorter or longer can never open a backup, and would only be found out after the whole file had been copied.
    fun fits() = password.length in 10..1024
    fun go() { if (fits()) { val typed = password; password = ""; submit(typed) } }
    AlertDialog(onDismissRequest = cancel, title = { Text("This backup is locked") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Enter the password you chose when you made it. It has at least 10 characters.")
            Field("Backup password", password, { password = it }, password = true, imeAction = ImeAction.Done, onDone = ::go)
        }
    }, confirmButton = { TextButton(::go, enabled = fits()) { Text("Continue") } },
        dismissButton = { TextButton(cancel) { Text("Cancel") } })
}

/** A password box for the dark card: its label is white and it may carry a hint. */
@Composable
internal fun OnDarkField(label: String, value: String, change: (String) -> Unit, hint: String? = null, imeAction: ImeAction = ImeAction.Next, error: String? = null) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    BasicTextField(value, change, Modifier.fillMaxWidth().then(if (error == null) Modifier else Modifier.semantics { error(error) }), singleLine = true,
        interactionSource = interaction,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = WebColors.ink), cursorBrush = SolidColor(WebColors.blue),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, capitalization = KeyboardCapitalization.None, imeAction = imeAction),
        visualTransformation = PasswordVisualTransformation(),
        decorationBox = { input -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(Color.White, RoundedCornerShape(16.dp))
                .border(if (focused || error != null) 2.dp else 1.dp, when { error != null -> WebColors.alert; focused -> WebColors.mint; else -> WebColors.fieldBorder }, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 14.dp), contentAlignment = Alignment.TopStart) {
                if (value.isEmpty() && hint != null) Text(hint, color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
                input()
            }
        } })
}

/**
 * Every project in one sheet. Billed is the project's recorded total, read only while the sheet is open.
 * An archived project is listed but cannot be picked; it is opened from Manage projects.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectSheet(vm: LedgerViewModel, projects: List<ProjectInfo>, selectedId: String, dismiss: () -> Unit,
    select: (String) -> Unit, manage: () -> Unit, create: () -> Unit) {
    ModalBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Projects", Modifier.padding(start = 6.dp, bottom = 6.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            projects.filter { !it.archived }.forEach { key(it.id) { ProjectChoice(vm, it, it.id == selectedId) { select(it.id) } } }
            projects.filter { it.archived }.forEach { project -> key(project.id) {
                Column(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 18.dp, vertical = 8.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.Center) {
                    Text(project.name, color = WebColors.muted, style = MaterialTheme.typography.titleMedium)
                    Text("Archived. Open it from Manage projects.", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                }
            } }
            val buttons: List<Pair<String, () -> Unit>> = listOf("New project" to create, "Manage projects" to manage)
            Spacer(Modifier.height(2.dp))
            if (largeText()) buttons.forEach { (label, click) -> OutlinedButton(click, Modifier.fillMaxWidth()) { Text(label) } }
            else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                buttons.forEach { (label, click) -> OutlinedButton(click, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)) { Text(label) } }
            }
        }
    }
}

@Composable
private fun ProjectChoice(vm: LedgerViewModel, project: ProjectInfo, selected: Boolean, click: () -> Unit) {
    val billed = remember(vm.repository, project.id) { vm.repository.summary(project.id) }.readLedger(vm)?.recordedPaise
    // No budget, or a budget of zero, is "not set": nothing to measure against, so no bar.
    val budget = project.budgetPaise?.takeIf { it > 0 }
    Surface(selected = selected, onClick = click, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = if (selected) WebColors.blueSoft else WebColors.soft, contentColor = WebColors.ink, border = if (selected) BorderStroke(2.dp, WebColors.blue) else null) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(project.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (selected) SetupIcon("check", size = 24.dp, tint = WebColors.blue, strokeWidth = 2.8f)
            }
            if (budget != null && billed != null) Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(Color.White).clearAndSetSemantics {}) {
                // Clamped to the track; the words below say when the bill is over the budget.
                val share = (billed.toDouble() / budget).coerceIn(0.0, 1.0).toFloat()
                if (share > 0f) Box(Modifier.fillMaxWidth(share).fillMaxHeight().background(WebColors.ink))
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(if (billed == null) "Adding up the bills" else "${Money.format(billed)} billed", Modifier.padding(end = 10.dp), color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                Text(if (budget == null) "No budget set" else "${Money.format(budget)} budget", color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (budget != null && billed != null && billed > budget)
                Text("Over budget by ${Money.format(Math.subtractExact(billed, budget))}", color = WebColors.alertText, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** One category in the list: indented under its parent, with what was billed to it and its options. */
@Composable
internal fun CategoryLine(name: String, depth: Int, note: String, amount: String?, divider: Boolean, enabled: Boolean, ownName: String,
    edit: () -> Unit, options: () -> Unit) {
    // The board's 1.3 counts here: beside an amount, a long name already breaks in the middle of a word.
    val stacked = LocalDensity.current.fontScale >= 1.3f
    Column {
        if (divider) HorizontalDivider(color = WebColors.line)
        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(start = (minOf(depth, 3) * 24).dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (depth > 0) Box(Modifier.size(width = 14.dp, height = 2.dp).background(WebColors.baseline).clearAndSetSemantics {})
            Column(Modifier.weight(1f).clickable(enabled, onClickLabel = "Edit name", role = Role.Button, onClick = edit).heightIn(min = 48.dp).padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically)) {
                Text(name, style = if (depth > 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                if (note.isNotBlank()) Text(note, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium)
                // At very large text the figure moves under the name, so neither is squeezed.
                if (stacked && amount != null) Text(amount, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            if (!stacked && amount != null) Text(amount, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            IconButton(options, Modifier.size(48.dp).semantics { contentDescription = "Options for $ownName" }, enabled = enabled) { SetupIcon("more", tint = WebColors.ink, strokeWidth = 3.4f) }
        }
    }
}

/**
 * What can be done to one category. Merge is offered only when [mergeNote] is given (a leaf that is not archived),
 * because a merge is refused for a category with others inside it. [reassign] moves only the bills filed directly under it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CategoryOptionsSheet(name: String, kindWord: String, archived: Boolean, mergeNote: String?, edit: () -> Unit,
    move: (String) -> Unit, merge: () -> Unit, reassign: (() -> Unit)?, archive: () -> Unit, dismiss: () -> Unit) {
    var moving by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp)) {
            Text("Options for $name", Modifier.padding(bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            SetupRow("Edit name", icon = "pen", divider = false, click = edit)
            SetupRow("Move up or down", icon = "swap", trailing = { WebIcon("chevron", Modifier.size(20.dp).rotate(if (moving) 90f else 0f), WebColors.muted) },
                state = if (moving) "Expanded" else "Collapsed") { moving = !moving }
            if (moving) listOf("Move up" to "up", "Move down" to "down", "Move to top" to "first", "Move to bottom" to "last").forEach { (label, direction) ->
                SetupRow(label, modifier = Modifier.padding(start = 38.dp), trailing = null) { move(direction) }
            }
            if (mergeNote != null) SetupRow("Merge into another $kindWord", mergeNote, icon = "book", click = merge)
            if (reassign != null) SetupRow("Reassign expenses only", "Moves the bills filed directly under it and keeps it in the list. You confirm first.", icon = "up", click = reassign)
            SetupRow(if (archived) "Unarchive" else "Archive", if (archived) "Shown again in new entries" else "Hidden from new entries, kept on old ones", icon = "folder", click = archive)
        }
    }
}

/** Picks the category a merge or move goes into. Nothing happens until it is confirmed afterwards. */
@Composable
internal fun CategoryTargetDialog(title: String, options: List<Pair<String, String>>, pick: (String) -> Unit, dismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Find where it goes", query, { query = it })
            val matching = options.filter { it.second.contains(query.trim(), true) }
            if (matching.isEmpty()) Text("No matches. Try another search.", color = WebColors.muted)
            LazyColumn(Modifier.heightIn(max = 340.dp)) { items(matching, key = { it.first }) { (id, label) -> CategoryRow(label, false, false) { pick(id) } } }
        }
    }, confirmButton = {}, dismissButton = { TextButton(dismiss) { Text("Cancel") } })
}
