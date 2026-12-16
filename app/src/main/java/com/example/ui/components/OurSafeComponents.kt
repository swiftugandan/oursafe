package com.example.ui.components

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.SecretCategory
import com.example.data.model.SyncTransport
import com.example.data.model.formatSyncTimestamp
import com.example.ui.theme.LocalOurSafeColors

fun categoryIcon(category: SecretCategory): ImageVector = when (category) {
    SecretCategory.HOME_WIFI -> Icons.Rounded.Wifi
    SecretCategory.TRAVEL -> Icons.Rounded.Flight
    SecretCategory.RECOVERY_CODES -> Icons.Rounded.VerifiedUser
    SecretCategory.HOME -> Icons.Rounded.Home
    SecretCategory.LOGINS -> Icons.Rounded.Key
    SecretCategory.FILES -> Icons.Rounded.Description
}

/**
 * OurSafe signature interlocking infinity-link mark matching the brand identity.
 */
@Composable
fun OurSafeLogoMark(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = h * 0.16f, cap = StrokeCap.Round)
        val linkW = w * 0.56f
        val linkH = h * 0.58f
        val radius = CornerRadius(linkH / 2f, linkH / 2f)

        // Left interlocking loop
        rotate(degrees = -18f, pivot = Offset(w * 0.34f, h * 0.52f)) {
            drawRoundRect(
                color = color,
                topLeft = Offset(w * 0.06f, (h - linkH) / 2f),
                size = Size(linkW, linkH),
                cornerRadius = radius,
                style = stroke
            )
        }
        // Right interlocking loop
        rotate(degrees = -18f, pivot = Offset(w * 0.66f, h * 0.48f)) {
            drawRoundRect(
                color = color,
                topLeft = Offset(w * 0.38f, (h - linkH) / 2f),
                size = Size(linkW, linkH),
                cornerRadius = radius,
                style = stroke
            )
        }
    }
}

/**
 * Delicate sage botanical corner flourish drawn in the top-right of editorial screens.
 */
@Composable
fun BotanicalCornerAccent(
    modifier: Modifier = Modifier
) {
    val leafColor = LocalOurSafeColors.current.botanicalTint
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        fun drawLeaf(start: Offset, end: Offset, bulge: Float, alpha: Float) {
            val mid = Offset((start.x + end.x) / 2f, (start.y + end.y) / 2f)
            val dx = end.x - start.x
            val dy = end.y - start.y
            val nx = -dy * bulge
            val ny = dx * bulge
            val path = Path().apply {
                moveTo(start.x, start.y)
                quadraticTo(mid.x + nx, mid.y + ny, end.x, end.y)
                quadraticTo(mid.x - nx * 0.8f, mid.y - ny * 0.8f, start.x, start.y)
                close()
            }
            drawPath(path = path, color = leafColor.copy(alpha = alpha))
            drawLine(
                color = leafColor.copy(alpha = alpha * 0.6f),
                start = start,
                end = end,
                strokeWidth = 1.6f
            )
        }

        val stem = Path().apply {
            moveTo(w * 1.02f, h * 0.05f)
            quadraticTo(w * 0.68f, h * 0.40f, w * 0.52f, h * 0.92f)
        }
        drawPath(stem, color = leafColor.copy(alpha = 0.55f), style = Stroke(width = 2.4f, cap = StrokeCap.Round))

        drawLeaf(Offset(w * 0.82f, h * 0.25f), Offset(w * 0.34f, h * 0.14f), 0.32f, 0.55f)
        drawLeaf(Offset(w * 0.72f, h * 0.44f), Offset(w * 0.26f, h * 0.52f), 0.30f, 0.48f)
        drawLeaf(Offset(w * 0.62f, h * 0.65f), Offset(w * 0.32f, h * 0.86f), 0.28f, 0.42f)
        drawLeaf(Offset(w * 0.88f, h * 0.48f), Offset(w * 1.04f, h * 0.78f), 0.28f, 0.46f)
    }
}

@Composable
fun InitialsBadge(
    initials: String,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    containerColor: Color = LocalOurSafeColors.current.primaryPillBg,
    contentColor: Color = LocalOurSafeColors.current.primaryPillText
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(containerColor),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initials.uppercase().take(2),
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.35f).sp
            ),
            color = contentColor
        )
    }
}

@Composable
fun SyncStatusPill(
    lastSyncedAt: Long?,
    transport: SyncTransport,
    isPaired: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val trustGreen = LocalOurSafeColors.current.trustGreen
    val statusText = when {
        lastSyncedAt != null -> "Last synced: ${formatSyncTimestamp(lastSyncedAt)} · ${transport.displayName}"
        isPaired -> "Connected via ${transport.displayName}"
        else -> "Local vault · Tap to connect partner"
    }

    val pillShape = RoundedCornerShape(999.dp)
    val pillColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.88f)
    val pillBorder = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f))

    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = if (isPaired) trustGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }

    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.minimumInteractiveComponentSize(),
            shape = pillShape,
            color = pillColor,
            border = pillBorder,
            content = content
        )
    } else {
        Surface(
            modifier = modifier,
            shape = pillShape,
            color = pillColor,
            border = pillBorder,
            content = content
        )
    }
}

/**
 * Animated dual-phone proximity wave illustration matching the Connect Your Phones screen.
 */
@Composable
fun DualPhoneProximityIllustration(
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "proximity_waves")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )
    val ringColor = MaterialTheme.colorScheme.primary
    val phoneBody = Color(0xFF1A1C1B)
    val phoneBezel = Color(0xFF2F3432)
    val logoOnPhone = Color(0xFFF7F4EE)

    Box(
        modifier = modifier.height(210.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxRadius = size.minDimension * 0.49f
            val horizontalSpan = (size.width * 0.27f).coerceIn(70.dp.toPx(), 96.dp.toPx())
            val scaleFactor = (horizontalSpan / 86.dp.toPx()).coerceIn(0.84f, 1.05f)

            // Base concentric proximity rings
            listOf(0.28f, 0.48f, 0.68f, 0.88f).forEachIndexed { idx, fraction ->
                drawCircle(
                    color = ringColor.copy(alpha = 0.14f - idx * 0.02f),
                    radius = maxRadius * fraction,
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )
            }

            // Live expanding dual-phase radar rings when connecting/discovering
            if (isActive) {
                val phases = listOf(pulse, (pulse + 0.5f) % 1f)
                phases.forEach { p ->
                    val r = maxRadius * (0.20f + 0.78f * p)
                    val a = (1f - p) * 0.36f
                    drawCircle(
                        color = ringColor.copy(alpha = a),
                        radius = r,
                        center = center,
                        style = Stroke(width = 2.6.dp.toPx())
                    )
                }
            }

            fun drawPhone(cx: Float, cy: Float, angle: Float) {
                val phoneW = 86.dp.toPx() * scaleFactor
                val phoneH = 152.dp.toPx() * scaleFactor
                val outerRadius = 18.dp.toPx() * scaleFactor
                val innerRadius = 15.dp.toPx() * scaleFactor
                rotate(degrees = angle, pivot = Offset(cx, cy)) {
                    // Subtle soft drop shadow
                    drawRoundRect(
                        color = Color.Black.copy(alpha = 0.16f),
                        topLeft = Offset(cx - phoneW / 2f + 3.dp.toPx(), cy - phoneH / 2f + 8.dp.toPx()),
                        size = Size(phoneW, phoneH),
                        cornerRadius = CornerRadius(outerRadius, outerRadius)
                    )
                    // Outer frame
                    drawRoundRect(
                        color = phoneBezel,
                        topLeft = Offset(cx - phoneW / 2f, cy - phoneH / 2f),
                        size = Size(phoneW, phoneH),
                        cornerRadius = CornerRadius(outerRadius, outerRadius)
                    )
                    // Inner matte screen
                    val inset = 3.dp.toPx() * scaleFactor
                    drawRoundRect(
                        color = phoneBody,
                        topLeft = Offset(cx - phoneW / 2f + inset, cy - phoneH / 2f + inset),
                        size = Size(phoneW - inset * 2, phoneH - inset * 2),
                        cornerRadius = CornerRadius(innerRadius, innerRadius)
                    )
                    // Top speaker pill
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.16f),
                        topLeft = Offset(cx - 12.dp.toPx() * scaleFactor, cy - phoneH / 2f + 10.dp.toPx() * scaleFactor),
                        size = Size(24.dp.toPx() * scaleFactor, 3.dp.toPx() * scaleFactor),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                    )
                    // Mini OurSafe infinity link centered on screen
                    val stroke = Stroke(width = 2.6.dp.toPx() * scaleFactor, cap = StrokeCap.Round)
                    val lw = 16.dp.toPx() * scaleFactor
                    val lh = 10.dp.toPx() * scaleFactor
                    val cr = CornerRadius(lh / 2f, lh / 2f)
                    rotate(-16f, Offset(cx - 4.dp.toPx() * scaleFactor, cy)) {
                        drawRoundRect(
                            color = logoOnPhone,
                            topLeft = Offset(cx - lw + 3.dp.toPx() * scaleFactor, cy - lh / 2f),
                            size = Size(lw, lh),
                            cornerRadius = cr,
                            style = stroke
                        )
                    }
                    rotate(-16f, Offset(cx + 4.dp.toPx() * scaleFactor, cy)) {
                        drawRoundRect(
                            color = logoOnPhone,
                            topLeft = Offset(cx - 3.dp.toPx() * scaleFactor, cy - lh / 2f),
                            size = Size(lw, lh),
                            cornerRadius = cr,
                            style = stroke
                        )
                    }
                }
            }

            drawPhone(center.x - horizontalSpan, center.y + 4.dp.toPx(), 10f)
            drawPhone(center.x + horizontalSpan, center.y + 4.dp.toPx(), -10f)
        }
    }
}

/**
 * Copies a secret value to the system clipboard with Android's sensitive-content flag
 * so it stays hidden in clipboard preview popups.
 */
fun copySecretPrivately(context: Context, label: String, secretValue: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val clip = ClipData.newPlainText(label, secretValue)
    val extras = PersistableBundle().apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        } else {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
    }
    clip.description.extras = extras
    clipboard.setPrimaryClip(clip)
}
