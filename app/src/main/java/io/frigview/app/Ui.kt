package io.frigview.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

// shadcn/ui neutral, dark
val BgDark = Color(0xFF0A0A0A)          // background
val PanelDark = Color(0xFF171717)       // card
val CardDark = Color(0xFF262626)        // muted
val ShadcnAccent = Color(0xFF404040)    // accent
val AccentCyan = Color(0xFFE5E5E5)      // primary
val PrimaryFg = Color(0xFF171717)       // primary-foreground
val UniFiBlueSoft = Color(0xFFD4D4D4)   // soft foreground
val UniFiHairline = Color(0x1FFFFFFF)   // border, white 12%
val UniFiGlass = Color(0xB80A0A0A)      // label over video
val LiveGreen = Color(0xFF22C55E)       // on, known
val WarnAmber = Color(0xFFEAB308)       // check this
val AlarmRed = Color(0xFFFF6467)        // needs a look
val DestructiveBg = Color(0xFF3B1A1B)   // quiet red surface
val TextBright = Color(0xFFFAFAFA)      // foreground
val TextMuted = Color(0xFFA1A1A1)       // muted-foreground

@OptIn(ExperimentalTextApi::class)
private fun geist(weight: Int) = Font(
    R.font.geist,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Geist = FontFamily(geist(400), geist(500), geist(600), geist(700))

private val shadcnColors = darkColorScheme(
    primary = AccentCyan,
    onPrimary = PrimaryFg,
    primaryContainer = CardDark,
    onPrimaryContainer = TextBright,
    secondary = CardDark,
    onSecondary = TextBright,
    secondaryContainer = CardDark,
    onSecondaryContainer = TextBright,
    background = BgDark,
    onBackground = TextBright,
    surface = PanelDark,
    onSurface = TextBright,
    surfaceVariant = CardDark,
    onSurfaceVariant = TextMuted,
    surfaceContainerHighest = CardDark,
    surfaceContainerHigh = PanelDark,
    outline = Color(0xFF737373),
    outlineVariant = UniFiHairline,
    error = AlarmRed,
    onError = BgDark,
)

@Composable
fun FrigViewTheme(content: @Composable () -> Unit) {
    val base = Typography()
    fun TextStyle.geist() = copy(fontFamily = Geist, letterSpacing = 0.sp)
    MaterialTheme(
        colorScheme = shadcnColors,
        typography = Typography(
            headlineSmall = base.headlineSmall.geist(),
            titleLarge = base.titleLarge.geist(),
            titleMedium = base.titleMedium.geist(),
            bodyLarge = base.bodyLarge.geist().copy(fontSize = 14.sp, lineHeight = 20.sp),
            bodyMedium = base.bodyMedium.geist(),
            bodySmall = base.bodySmall.geist(),
            labelLarge = base.labelLarge.geist(),
            labelMedium = base.labelMedium.geist(),
            labelSmall = base.labelSmall.geist(),
        ),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(14.dp),
            extraLarge = RoundedCornerShape(14.dp),
        ),
        content = content,
    )
}

enum class ShVariant { Primary, Outline, Ghost, Destructive }

/** The bars at the edges of the screen, and the camera hole, which is at the side when the phone is. */
@Composable
fun screenEdges(): WindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/** Waits, and goes on waiting for as long as the app isn't on screen. */
suspend fun Lifecycle.delayInFront(ms: Long) {
    delay(ms)
    currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
}

@Composable
fun ShButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ShVariant = ShVariant.Outline,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val fg = when (variant) {
        ShVariant.Primary -> PrimaryFg
        ShVariant.Destructive -> BgDark
        else -> TextBright
    }
    val bg = when (variant) {
        ShVariant.Primary -> AccentCyan
        ShVariant.Destructive -> AlarmRed
        ShVariant.Outline -> Color(0x0AFFFFFF)
        ShVariant.Ghost -> Color.Transparent
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        color = bg,
        contentColor = fg,
        border = if (variant == ShVariant.Outline) BorderStroke(1.dp, Color(0x26FFFFFF)) else null,
        modifier = modifier.alpha(if (enabled) 1f else 0.5f).heightIn(min = 40.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp))
            Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun ShIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = TextBright,
    outlined: Boolean = true,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        color = if (outlined) Color(0x0AFFFFFF) else Color.Transparent,
        border = if (outlined) BorderStroke(1.dp, Color(0x26FFFFFF)) else null,
        modifier = modifier.size(40.dp).alpha(if (enabled) 1f else 0.5f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(19.dp))
        }
    }
}

@Composable
fun ShCard(
    modifier: Modifier = Modifier,
    borderColor: Color = UniFiHairline,
    padding: PaddingValues = PaddingValues(16.dp),
    spacing: Int = 12,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PanelDark)
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing.dp),
        content = content,
    )
}

@Composable
fun ShCardTitle(title: String, description: String? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = TextBright, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (description != null) Text(description, color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        trailing()
    }
}

@Composable
fun ShBadge(text: String, dot: Color? = null, alert: Boolean = false, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(if (alert) AlarmRed else Color.Transparent)
            .then(if (alert) Modifier else Modifier.border(1.dp, Color(0x26FFFFFF), CircleShape))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
        Text(text, color = if (alert) BgDark else TextBright, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Selectable chip for filters. */
@Composable
fun UniFiFilterPill(text: String, selected: Boolean, badgeRed: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.5f)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) AccentCyan else Color(0x0AFFFFFF))
            .border(1.dp, if (selected) AccentCyan else Color(0x26FFFFFF), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button) { onClick() }
            .heightIn(min = 40.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (badgeRed) Box(Modifier.size(7.dp).clip(CircleShape).background(AlarmRed))
        Text(text, color = if (selected) PrimaryFg else TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** shadcn Tabs: one choice out of a few. */
@Composable
fun ShTabs(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(
        modifier = modifier.clip(RoundedCornerShape(10.dp)).background(CardDark).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) ShadcnAccent else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(i) }
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (on) TextBright else TextMuted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun SettingSwitch(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = TextBright, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            if (subtitle != null) Text(subtitle, color = TextMuted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        ShSwitch(checked, enabled, onCheckedChange)
    }
}

@Composable
fun ShSwitch(checked: Boolean, enabled: Boolean = true, onCheckedChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = BgDark,
            checkedTrackColor = AccentCyan,
            uncheckedThumbColor = TextBright,
            uncheckedTrackColor = ShadcnAccent,
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    destructive: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelDark,
        title = { Text(title, color = TextBright, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
        text = { Text(text, color = TextMuted, fontSize = 14.sp, lineHeight = 20.sp) },
        confirmButton = {
            ShButton(
                confirm,
                onClick = { onDismiss(); onConfirm() },
                variant = if (destructive) ShVariant.Destructive else ShVariant.Primary,
            )
        },
        dismissButton = { ShButton("Cancel", onClick = onDismiss) },
    )
}

/** shadcn form field: the label sits above the box so long labels stay readable. */
@Composable
fun ShField(
    label: String?,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    secret: Boolean = false,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    leadingIcon: ImageVector? = null,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    var shown by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label != null) Text(label, color = TextBright, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = placeholder?.let { { Text(it, color = Color(0xFF737373), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            leadingIcon = leadingIcon?.let { { Icon(it, contentDescription = null, tint = TextMuted, modifier = Modifier.size(18.dp)) } },
            trailingIcon = if (!secret) null else {
                {
                    IconButton(onClick = { shown = !shown }) {
                        Icon(
                            if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (shown) "Hide" else "Show",
                            tint = TextMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
            visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password) else keyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            shape = RoundedCornerShape(8.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Color(0x0AFFFFFF),
                unfocusedContainerColor = Color(0x0AFFFFFF),
                focusedBorderColor = Color(0xFF737373),
                unfocusedBorderColor = Color(0x26FFFFFF),
                focusedTextColor = TextBright,
                unfocusedTextColor = TextBright,
                cursorColor = TextBright,
            ),
            modifier = Modifier.fillMaxWidth().then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
        )
    }
}

@Composable
fun ShDivider() = HorizontalDivider(color = UniFiHairline)
