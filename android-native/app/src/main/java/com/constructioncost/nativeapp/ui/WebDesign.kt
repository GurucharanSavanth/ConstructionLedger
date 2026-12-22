package com.constructioncost.nativeapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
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
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object WebColors {
    val ink = Color(0xFF0F241E)
    val muted = Color(0xFF3F574F)
    val fieldBorder = Color(0xFF7F8F88)
    val line = Color(0xFFDCE9E3)
    val soft = Color(0xFFF1F7F4)
    val background = Color(0xFFEAF3EF)
    val header = background
    val blue = Color(0xFF0B5347)
    val blueSoft = Color(0xFFD3ECE3)
    val teal = blue
    val mint = Color(0xFFBFE8DB)
    val track = Color(0xFFD3E6DE)
    // Money already settled, and money paid that is not on a bill yet.
    val settled = Color(0xFF0A7A66)
    val free = Color(0xFF7CCBB4)
    // Something needs doing: peach ground with its own dark inks.
    val alert = Color(0xFFFFD9C7)
    val alertText = Color(0xFF7A2B0C)
    val alertInk = Color(0xFF3A1406)
    // Unpaid money; told apart from settled under colour-vision simulation, and always labelled too.
    val gaugeUnpaid = Color(0xFFF2814E)
    val baseline = Color(0xFF7F8F88)
}

// Built once: ColorScheme has no equals, so recreating it per call invalidates the whole subtree.
private val webColors = lightColorScheme(primary = WebColors.blue, onPrimary = Color.White,
    primaryContainer = WebColors.mint, onPrimaryContainer = WebColors.ink,
    secondary = WebColors.teal, secondaryContainer = WebColors.mint, onSecondaryContainer = WebColors.ink,
    background = WebColors.background, surface = Color.White, surfaceVariant = WebColors.soft,
    surfaceContainer = Color.White, surfaceContainerLow = Color.White, surfaceContainerHigh = Color.White, surfaceContainerHighest = WebColors.soft,
    onSurface = WebColors.ink, onBackground = WebColors.ink,
    onSurfaceVariant = WebColors.muted, outline = WebColors.line,
    outlineVariant = WebColors.line, error = Color(0xFFB3261E))

@OptIn(ExperimentalTextApi::class)
private val figtree = FontFamily(listOf(400, 500, 600, 700, 800).map { weight ->
    Font(R.font.figtree, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight))) })
private val webTypography = Typography().let { base ->
    // tnum: equal-width digits, so amounts line up down a list.
    fun TextStyle.web(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Float = 0f) =
        copy(fontFamily = figtree, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.sp, fontFeatureSettings = "tnum")
    base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = figtree), displayMedium = base.displayMedium.copy(fontFamily = figtree),
        displaySmall = base.displaySmall.copy(fontFamily = figtree), headlineLarge = base.headlineLarge.copy(fontFamily = figtree),
        headlineMedium = base.headlineMedium.copy(fontFamily = figtree),
        headlineSmall = base.headlineSmall.web(31, 35, FontWeight.Bold, -0.8f),
        titleLarge = base.titleLarge.web(21, 27, FontWeight.Bold, -0.3f),
        titleMedium = base.titleMedium.web(16, 21, FontWeight.SemiBold),
        titleSmall = base.titleSmall.web(14, 19, FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.web(16, 23),
        bodyMedium = base.bodyMedium.web(14, 20),
        bodySmall = base.bodySmall.web(13, 18),
        labelLarge = base.labelLarge.web(15, 20, FontWeight.SemiBold),
        labelMedium = base.labelMedium.web(13, 17, FontWeight.SemiBold),
        labelSmall = base.labelSmall.web(12, 16, FontWeight.Medium)) }
private val webShapes = Shapes(extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(22.dp), large = RoundedCornerShape(28.dp), extraLarge = RoundedCornerShape(32.dp))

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
    "activity" -> R.drawable.ic_receipt_long
    "vendors" -> R.drawable.ic_group
    "menu" -> R.drawable.ic_menu
    "documents" -> if (filled) R.drawable.ic_folder_fill else R.drawable.ic_folder
    "time" -> R.drawable.ic_history
    "download" -> R.drawable.ic_download
    "share" -> R.drawable.ic_share
    "settings" -> R.drawable.ic_settings
    "backup" -> R.drawable.ic_settings_backup_restore
    "back" -> R.drawable.ic_arrow_back
    "chevron" -> R.drawable.ic_chevron_right
    "close" -> R.drawable.ic_close
    "search" -> R.drawable.ic_search
    "edit" -> R.drawable.ic_edit
    "add" -> R.drawable.ic_add
    "filter", "sort" -> R.drawable.ic_filter_list
    "calendar" -> R.drawable.ic_calendar_month
    "camera" -> R.drawable.ic_photo_camera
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
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp), color = color) {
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

/** Segmented control: two to four short choices that swap the content below. */
@Composable
internal fun WebTabs(options: List<Pair<String,String>>, selected: String, modifier: Modifier = Modifier, describe: (String) -> String? = { null }, select: (String) -> Unit) {
    Row(modifier.fillMaxWidth().background(WebColors.track, CircleShape).padding(4.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEach { (key,label) ->
            val on = selected == key
            Surface(selected = on, onClick = { select(key) }, shape = CircleShape, color = if(on) WebColors.blue else Color.Transparent,
                contentColor = if(on) Color.White else WebColors.ink,
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp).semantics { describe(key)?.let { contentDescription = it } }) {
                Box(Modifier.padding(horizontal = 4.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
internal fun WebListRow(title: String, subtitle: String, amount: String? = null, divider: Boolean = true, leading: (@Composable () -> Unit)? = null, click: (() -> Unit)? = null) {
    Column {
        Row(Modifier.fillMaxWidth().then(if(click != null) Modifier.clickable(onClick=click) else Modifier).padding(vertical=14.dp),
            horizontalArrangement=Arrangement.spacedBy(10.dp), verticalAlignment=Alignment.CenterVertically) {
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(title, style=MaterialTheme.typography.titleMedium)
                if(subtitle.isNotBlank()) Text(subtitle,color=WebColors.muted,style=MaterialTheme.typography.bodyMedium)
            }
            if(amount != null) Text(amount,style=MaterialTheme.typography.titleMedium)
            if(click != null) WebIcon("chevron",Modifier.size(16.dp),WebColors.muted)
        }
        if(divider) HorizontalDivider(color=WebColors.line)
    }
}

@Composable
internal fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    androidx.compose.material3.Button(onClick, modifier.heightIn(min=50.dp), enabled=enabled,
        shape=CircleShape,contentPadding=PaddingValues(horizontal=22.dp,vertical=12.dp),content=content)
}

@Composable
internal fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = CircleShape,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal=20.dp,vertical=12.dp),
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(containerColor=WebColors.mint,contentColor=WebColors.ink),
    content: @Composable RowScope.() -> Unit) {
    androidx.compose.material3.OutlinedButton(onClick,modifier.heightIn(min=50.dp),enabled=enabled,shape=shape,
        border=border,colors=colors,contentPadding=contentPadding,content=content)
}
