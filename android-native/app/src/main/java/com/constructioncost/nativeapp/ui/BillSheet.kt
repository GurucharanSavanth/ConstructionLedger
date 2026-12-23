package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/** A sheet from the foot of the screen. It does not swipe away, so a scroll cannot lose what was typed in it. */
@Composable
internal fun BillSheet(dismiss: () -> Unit, tapOutsideCloses: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    // Edge to edge, so the white sheet reaches the foot of the screen; its content keeps clear of the bars and keyboard.
    Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DialogBars(darkNavigationIcons = true)
        Box(Modifier.fillMaxSize().pointerInput(tapOutsideCloses) { detectTapGestures { if (tapOutsideCloses) dismiss() } }.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(top = 24.dp),
            contentAlignment = Alignment.BottomCenter) {
            Surface(Modifier.widthIn(max = 640.dp).fillMaxWidth().pointerInput(Unit) { detectTapGestures { } },
                shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp), color = Color.White, contentColor = WebColors.ink) {
                Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 20.dp)) {
                    Box(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 14.dp).size(44.dp, 5.dp).background(WebColors.fieldBorder, CircleShape))
                    content()
                }
            }
        }
    }
}

/**
 * A dialog drawn edge to edge picks its own bar icons, whatever the app theme asks for: light over the dark review page
 * or the dimmed top, and dark over a white sheet's foot or a pale page.
 */
@Composable
internal fun DialogBars(darkNavigationIcons: Boolean, darkStatusIcons: Boolean = false) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).run {
            isAppearanceLightStatusBars = darkStatusIcons
            isAppearanceLightNavigationBars = darkNavigationIcons
        }
    }
}

@Composable
internal fun CloseButton(description: String, close: () -> Unit) {
    IconButton(close, Modifier.size(48.dp).semantics { contentDescription = description }) { WebIcon("close", tint = WebColors.ink) }
}

/** A white card of the bill form. */
@Composable
internal fun BillCard(modifier: Modifier = Modifier, spacing: Int = 16, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(30.dp), color = Color.White) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(spacing.dp), content = content)
    }
}

/** The small grey heading over a group. */
@Composable
internal fun SmallHeading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, color = WebColors.muted, style = MaterialTheme.typography.titleSmall)
}

/** [Field] with a placeholder, words at its end and right-aligned figures, as the boards draw them. */
@Composable
internal fun BillInput(value: String, change: (String) -> Unit, modifier: Modifier = Modifier, label: String? = null,
    description: String? = null, placeholder: String = "", numeric: Boolean = false, enabled: Boolean = true, error: String? = null,
    alignEnd: Boolean = false, trailing: (@Composable () -> Unit)? = null, leading: (@Composable () -> Unit)? = null,
    transformation: VisualTransformation = VisualTransformation.None) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val keep: (String) -> Unit = if (transformation === groupRupees) { next -> change(keptAmount(value, next)) } else change
    BasicTextField(value, keep, modifier.then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })
        .then(if (error == null) Modifier else Modifier.semantics { error(error) }), enabled = enabled, singleLine = true,
        interactionSource = interaction,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = WebColors.ink, textAlign = if (alignEnd) TextAlign.End else TextAlign.Start),
        cursorBrush = SolidColor(WebColors.blue),
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text,
            capitalization = if (numeric) KeyboardCapitalization.None else KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        visualTransformation = transformation,
        decorationBox = { input ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (label != null) Text(label, style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).background(Color.White, RoundedCornerShape(17.dp))
                    .border(if (focused || error != null) 2.dp else 1.5.dp,
                        when { error != null -> WebColors.alertText; focused -> WebColors.blue; else -> WebColors.fieldBorder }, RoundedCornerShape(17.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    leading?.invoke()
                    Box(Modifier.weight(1f), contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart) {
                        if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
                        input()
                    }
                    trailing?.invoke()
                }
                if (error != null) ErrorText(error)
            }
        })
}

@Composable
internal fun ErrorText(message: String, modifier: Modifier = Modifier) {
    Text(message, modifier, color = WebColors.alertText, style = MaterialTheme.typography.titleSmall)
}

/** The mint unit picker beside a quantity or a rate. */
@Composable
internal fun UnitButton(name: String, unit: String, prefix: String = "", modifier: Modifier = Modifier, choose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Surface(onClick = { open = true }, modifier = Modifier.heightIn(min = 54.dp).semantics { contentDescription = "$name: $unit" },
            shape = RoundedCornerShape(17.dp), color = WebColors.mint, contentColor = WebColors.ink) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(prefix + unitName(unit), style = MaterialTheme.typography.titleMedium)
                WebIcon("chevron", Modifier.size(16.dp).rotate(90f), WebColors.ink)
            }
        }
        DropdownMenu(open, { open = false }) {
            billUnits.forEach { option ->
                DropdownMenuItem({ Text(prefix + unitName(option), fontWeight = if (option == unit) FontWeight.Bold else FontWeight.Normal) },
                    { open = false; choose(option) })
            }
        }
    }
}

/** An outlined pill for a small action such as "Multiply by 1". */
@Composable
internal fun OutlinePill(text: String, modifier: Modifier = Modifier, icon: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), shape = CircleShape, color = Color.White, contentColor = WebColors.ink,
        border = BorderStroke(1.5.dp, WebColors.fieldBorder)) {
        Row(Modifier.padding(horizontal = 15.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) WebIcon(icon, Modifier.size(18.dp), WebColors.ink)
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** A filled chip showing its value, e.g. "Bill number SBS-1204". */
@Composable
internal fun ValueChip(name: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), shape = CircleShape, color = WebColors.mint, contentColor = WebColors.ink) {
        FlowRow(Modifier.padding(horizontal = 15.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(name, color = WebColors.muted, style = MaterialTheme.typography.labelLarge)
            Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}

/** A button for dropping or removing something, in brick ink so it never looks like the main action. */
@Composable
internal fun QuietDanger(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = WebColors.alertText)) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
internal fun SoftButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: String? = null, onClick: () -> Unit) {
    OutlinedButton(onClick, modifier, enabled = enabled) {
        if (icon != null) WebIcon(icon, Modifier.padding(end = 8.dp).size(20.dp), WebColors.ink)
        Text(text, textAlign = TextAlign.Center)
    }
}
