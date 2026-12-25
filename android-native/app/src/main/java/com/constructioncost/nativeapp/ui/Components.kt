package com.constructioncost.nativeapp.ui

import androidx.compose.ui.draw.rotate
import android.app.DatePickerDialog
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.sp
import com.constructioncost.nativeapp.domain.ClassificationInfo
import java.time.LocalDate

/** [placeholder] is the hint in the empty box. [onDark] is for a dark card: a white label, and the caller writes out the [error]. */
@Composable
internal fun Field(label: String, value: String, change: (String) -> Unit, modifier: Modifier = Modifier,
    numeric: Boolean = false, multiline: Boolean = false, password: Boolean = false, enabled: Boolean = true, showLabel: Boolean = true,
    error: String? = null, imeAction: ImeAction = if (multiline) ImeAction.Default else ImeAction.Next, onDone: (() -> Unit)? = null,
    transformation: VisualTransformation = VisualTransformation.None, align: TextAlign = TextAlign.Start, placeholder: String? = if (showLabel) null else label, onDark: Boolean = false) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val keep: (String) -> Unit = if (transformation === groupRupees) { next -> change(keptAmount(value, next)) } else change
    BasicTextField(value, keep, modifier.fillMaxWidth().then(if(showLabel) Modifier else Modifier.semantics { contentDescription = label })
        .then(if (error == null) Modifier else Modifier.semantics { error(error) }), enabled = enabled,
        singleLine = !multiline, minLines = if (multiline) 3 else 1,
        interactionSource = interaction, textStyle = MaterialTheme.typography.bodyLarge.copy(color = WebColors.ink, textAlign = align),
        cursorBrush = SolidColor(WebColors.blue),
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else if (password) KeyboardType.Password else KeyboardType.Text,
            capitalization = if (numeric || password) KeyboardCapitalization.None else KeyboardCapitalization.Sentences, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = onDone?.let { done -> { done() } }),
        visualTransformation = if (password) PasswordVisualTransformation() else transformation,
        decorationBox = { input -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if(showLabel) Text(label, color = if (onDark) androidx.compose.ui.graphics.Color.White else WebColors.ink, fontSize = 14.sp, fontWeight = if (onDark) FontWeight.SemiBold else FontWeight.Medium)
            Box(Modifier.fillMaxWidth().heightIn(min = if(multiline) 94.dp else 52.dp).background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(16.dp))
                .border(if (focused || error != null) 2.dp else 1.dp, when { error != null -> if (onDark) WebColors.alert else MaterialTheme.colorScheme.error; focused -> if (onDark) WebColors.mint else WebColors.blue; else -> WebColors.fieldBorder }, RoundedCornerShape(16.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp), contentAlignment = Alignment.TopStart) {
                // The input fills the box, so [align] has the whole width to work in.
                Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
                    if(placeholder != null && value.isEmpty()) Text(placeholder,color=WebColors.muted,style=MaterialTheme.typography.bodyLarge)
                    input()
                }
            }
            if (error != null && !onDark) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        } })
}

@Composable
internal fun DateField(label: String, value: String, change: (String) -> Unit) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label,fontSize=13.sp,color=WebColors.muted)
        Box {
            Field("$label, year-month-day",value,change,showLabel=false,placeholder="yyyy-MM-dd")
            IconButton(onClick = { pickDate(context, value, change) },modifier=Modifier.align(Alignment.CenterEnd).size(42.dp)) { WebIcon("calendar",Modifier.size(18.dp).semantics { contentDescription="Choose $label" }) }
        }
    }
}

/** The system date picker, opened on [value] or on today when that is not a date yet. */
internal fun pickDate(context: Context, value: String, change: (String) -> Unit) {
    val date = runCatching { LocalDate.parse(value) }.getOrDefault(LocalDate.now())
    DatePickerDialog(context, { _, year, month, day -> change(LocalDate.of(year, month + 1, day).toString()) },
        date.year, date.monthValue - 1, date.dayOfMonth).show()
}

@Composable
internal fun Section(title: String, expandedInitially: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(expandedInitially) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton({ expanded = !expanded }, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }, contentPadding = PaddingValues(0.dp)) {
                Text("${if(expanded) "▾" else "▸"} $title", Modifier.weight(1f))
            }
            if (expanded) content()
    }
}

@Composable
internal fun Choice(label: String, selected: String?, options: List<Pair<String, String>>, choose: (String) -> Unit, modifier: Modifier = Modifier,
    allowNone: Boolean = true, showLabel: Boolean = true, emptyLabel: String = "None", onCreate: (() -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.first == selected }?.second ?: selected?.takeIf { it.isNotBlank() } ?: emptyLabel
    ChoiceTrigger(label, current, modifier, showLabel) { open = true }
    if (open) PickDialog("Choose $label", "Search $label", options, selected, "Close", { open = false }, first = {
        if (allowNone) item { TextButton({ choose(""); open = false }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("None / unclassified") } }
        if (onCreate != null) item { TextButton({ open = false; onCreate() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Create category…") } }
    }) { choose(it); open = false }
}

/** A searchable list to pick one of [options] from; [first] goes above them, and [selected] is marked and announced. */
@Composable
internal fun PickDialog(title: String, search: String, options: List<Pair<String, String>>, selected: String?, closeLabel: String, close: () -> Unit,
    first: LazyListScope.() -> Unit = {}, pick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(search, query, { query = it })
            val matching = options.filter { it.second.contains(query.trim(), true) }
            if (matching.isEmpty()) Text("No matches. Try another search.", color = WebColors.muted)
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                first()
                items(matching, key = { it.first }) { (id, name) -> CategoryRow(name, id == selected, false) { pick(id) } }
            }
        }
    }, confirmButton = { TextButton(close) { Text(closeLabel) } })
}

@Composable
internal fun ChoiceTrigger(label: String, current: String, modifier: Modifier = Modifier, showLabel: Boolean = true, open: () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showLabel) Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        OutlinedButton(open, Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) { contentDescription = "$label: $current" }, shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, WebColors.fieldBorder),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp), colors = ButtonDefaults.outlinedButtonColors(containerColor = androidx.compose.ui.graphics.Color.White, contentColor = WebColors.ink)) {
            Text(current, Modifier.weight(1f), fontWeight = FontWeight.Normal, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis); WebIcon("chevron", Modifier.size(16.dp).rotate(90f), WebColors.muted)
        }
    }
}

internal fun classificationPaths(nodes: List<ClassificationInfo>): Map<String, String> {
    val byId = nodes.associateBy { it.id }
    val paths = HashMap<String, String>(nodes.size * 2)
    fun path(node: ClassificationInfo, depth: Int): String = paths[node.id] ?: run {
        val parent = node.parentId?.let(byId::get)
        (if (parent == null || depth >= nodes.size) node.name else path(parent, depth + 1) + " / " + node.name).also { paths[node.id] = it }
    }
    nodes.forEach { path(it, 0) }
    return paths
}

@Composable
internal fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = change), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(vertical = 12.dp))
        Switch(checked, onCheckedChange = null, colors = switchColors())
    }
}

/** The board's off switch. The default one all but vanishes on white. */
@Composable
internal fun switchColors() = SwitchDefaults.colors(uncheckedTrackColor = WebColors.fieldBorder, uncheckedBorderColor = WebColors.fieldBorder,
    uncheckedThumbColor = androidx.compose.ui.graphics.Color.White)

@Composable
internal fun RecordCard(title: String, subtitle: String, amount: String? = null, click: (() -> Unit)? = null) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = androidx.compose.ui.graphics.Color.White) {
        Column(Modifier.then(if (click != null) Modifier.clickable(onClick = click) else Modifier).padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (amount != null) Text(amount, style = MaterialTheme.typography.titleLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun Title(text: String) { Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall) }

@Composable
internal fun Confirm(title: String, explanation: String, confirm: () -> Unit, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title.trim()) }, text = { Text(explanation.trim()) },
        confirmButton = { TextButton({ dismiss(); confirm() }) { Text(title.trim().removeSuffix("?")) } },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } })
}
