package com.constructioncost.nativeapp.ui

import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.constructioncost.nativeapp.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object WebColors {
    val ink = Color(0xFF243630)
    val muted = Color(0xFF5B6A64)
    val fieldBorder = Color(0xFF7F8F88)
    val line = Color(0xFFE1E7E2)
    val soft = Color(0xFFF4F7F4)
    val background = Color(0xFFF6F7F5)
    val header = Color(0xFFFCFDFB)
    val blue = Color(0xFF17665A)
    val blueSoft = Color(0xFFE9F1EC)
    val teal = Color(0xFF17665A)
    // Categorical slots pass colour-vision and contrast checks on white; the sixth is the neutral "Other".
    val chart = listOf(Color(0xFF00826E), Color(0xFFC96F12), Color(0xFF3566B0), Color(0xFFB0446F), Color(0xFF6E8B1F), Color(0xFF8C9691))
    val baseline = Color(0xFF7F8F88)
}

// Built once: ColorScheme has no equals, so recreating it per call invalidates the whole subtree.
private val webColors = lightColorScheme(primary = WebColors.blue, onPrimary = Color.White,
    secondary = WebColors.teal, background = WebColors.background, surface = Color.White,
    surfaceContainer = Color.White, surfaceContainerLow = WebColors.soft,
    onSurface = WebColors.ink, onBackground = WebColors.ink,
    onSurfaceVariant = WebColors.muted, outline = WebColors.line,
    outlineVariant = WebColors.line, error = Color(0xFFC04C56))
private val webTypography = Typography().let { base -> base.copy(
    headlineSmall = base.headlineSmall.copy(fontSize = 25.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.7).sp),
    titleLarge = base.titleLarge.copy(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = base.bodyLarge.copy(fontSize = 15.sp, lineHeight = 23.sp),
    bodyMedium = base.bodyMedium.copy(fontSize = 13.sp, lineHeight = 20.sp),
    labelLarge = base.labelLarge.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)) }
private val webShapes = Shapes(extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(17.dp), large = RoundedCornerShape(17.dp), extraLarge = RoundedCornerShape(20.dp))

@Composable
internal fun WebTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = webColors, typography = webTypography, shapes = webShapes, content = content)

@Composable
internal fun WebIcon(name: String, modifier: Modifier = Modifier, tint: Color = WebColors.blue, filled: Boolean = false) {
    Icon(painterResource(webIconResource(name, filled)), null, modifier.size(22.dp), tint)
}

/** Material Symbols Rounded (Apache-2.0); [filled] marks the selected navigation destination. */
private fun webIconResource(name: String, filled: Boolean): Int = when (name) {
    "home" -> if (filled) R.drawable.ic_home_fill else R.drawable.ic_home
    "entry" -> if (filled) R.drawable.ic_add_box_fill else R.drawable.ic_add_box
    "activity" -> if (filled) R.drawable.ic_history_fill else R.drawable.ic_history
    "documents" -> if (filled) R.drawable.ic_folder_fill else R.drawable.ic_folder
    "explore" -> if (filled) R.drawable.ic_bar_chart_fill else R.drawable.ic_bar_chart
    "time" -> R.drawable.ic_history
    "download" -> R.drawable.ic_download
    "share" -> R.drawable.ic_share
    "settings" -> R.drawable.ic_settings
    "backup" -> R.drawable.ic_settings_backup_restore
    "back" -> R.drawable.ic_arrow_back
    "chevron" -> R.drawable.ic_chevron_right
    "close" -> R.drawable.ic_close
    "calendar" -> R.drawable.ic_calendar_month
    "money" -> R.drawable.ic_currency_rupee
    "contract" -> R.drawable.ic_contract
    "allocate" -> R.drawable.ic_swap_horiz
    "labour" -> R.drawable.ic_engineering
    "purchase" -> R.drawable.ic_shopping_cart
    "other" -> R.drawable.ic_more_horiz
    else -> R.drawable.ic_receipt_long
}

@Composable
internal fun WebCard(modifier: Modifier = Modifier, color: Color = Color.White, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = color,
        border = BorderStroke(1.dp, WebColors.line)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun PageHeading(title: String, description: String, action: (@Composable () -> Unit)? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            action?.invoke()
        }
        if(description.isNotBlank()) Text(description, color = WebColors.muted, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun EmptyPanel(title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, color = WebColors.muted, style = MaterialTheme.typography.bodyMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
internal fun WebTabs(options: List<Pair<String,String>>, selected: String, select: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        options.forEach { (key,label) ->
            Surface(selected = selected == key, onClick = { select(key) }, shape = RoundedCornerShape(10.dp),
                color = if(selected == key) WebColors.blueSoft else Color.White,
                border = BorderStroke(1.dp, if(selected == key) Color(0xFFBFD8CE) else WebColors.line)) {
                Text(label, Modifier.padding(horizontal=14.dp,vertical=11.dp), color=if(selected==key) WebColors.blue else WebColors.muted,
                    fontSize=13.sp, fontWeight=FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun WebListRow(title: String, subtitle: String, amount: String? = null, click: (() -> Unit)? = null) {
    Column {
        Row(Modifier.fillMaxWidth().then(if(click != null) Modifier.clickable(onClick=click) else Modifier).padding(vertical=14.dp),
            horizontalArrangement=Arrangement.spacedBy(10.dp), verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(title, style=MaterialTheme.typography.titleMedium)
                if(subtitle.isNotBlank()) Text(subtitle,color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
            }
            if(amount != null) Text(amount,style=MaterialTheme.typography.titleMedium)
            if(click != null) WebIcon("chevron",Modifier.size(16.dp),WebColors.muted)
        }
        HorizontalDivider(color=WebColors.line)
    }
}

@Composable
internal fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    androidx.compose.material3.Button(onClick, modifier.heightIn(min=42.dp), enabled=enabled,
        shape=RoundedCornerShape(7.dp),contentPadding=PaddingValues(horizontal=16.dp,vertical=10.dp),content=content)
}

@Composable
internal fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(7.dp),
    border: BorderStroke = BorderStroke(1.dp, WebColors.line),
    contentPadding: PaddingValues = PaddingValues(horizontal=16.dp,vertical=10.dp),
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(contentColor=WebColors.ink),
    content: @Composable RowScope.() -> Unit) {
    androidx.compose.material3.OutlinedButton(onClick,modifier.heightIn(min=42.dp),enabled=enabled,shape=shape,
        border=border,colors=colors,contentPadding=contentPadding,content=content)
}
