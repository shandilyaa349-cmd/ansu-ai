package com.ansu.ai.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ansu.ai.core.model.AgentRole
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.RiskLevel
import com.ansu.ai.ui.theme.AnsuColors

@Composable
fun ObsidianCard(
    modifier: Modifier = Modifier,
    containerColor: Color = AnsuColors.ObsidianElevated,
    borderColor: Color = AnsuColors.SubtleBorder,
    cornerRadius: Dp = 18.dp,
    contentPadding: Dp = 14.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val border = BorderStroke(1.dp, borderColor)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = shape,
            color = containerColor,
            border = border
        ) {
            Column(
                modifier = Modifier.padding(contentPadding),
                content = content
            )
        }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = containerColor,
            border = border
        ) {
            Column(
                modifier = Modifier.padding(contentPadding),
                content = content
            )
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    accent: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = false,
    icon: ImageVector? = null
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
                Spacer(modifier = Modifier.width(5.dp))
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = accent,
                    fontWeight = FontWeight.SemiBold
                ),
                maxLines = 1
            )
        }
    }
}

fun assistantStateColor(state: AssistantState): Color = when (state) {
    AssistantState.IDLE -> AnsuColors.TextSecondary
    AssistantState.LISTENING -> AnsuColors.ElectricCyan
    AssistantState.THINKING -> AnsuColors.NeuralViolet
    AssistantState.ACTING -> Color(0xFF38BDF8)
    AssistantState.SPEAKING -> AnsuColors.SignalMint
    AssistantState.PAUSED -> Color(0xFF67E8F9)
    AssistantState.AWAITING_APPROVAL -> AnsuColors.SignalAmber
    AssistantState.SUCCESS -> AnsuColors.SignalMint
    AssistantState.ERROR -> AnsuColors.SignalRose
}

fun assistantStateLabel(state: AssistantState): String = when (state) {
    AssistantState.IDLE -> "Ready"
    AssistantState.LISTENING -> "Listening"
    AssistantState.THINKING -> "Thinking"
    AssistantState.ACTING -> "Acting"
    AssistantState.SPEAKING -> "Speaking"
    AssistantState.PAUSED -> "PAUSED"
    AssistantState.AWAITING_APPROVAL -> "Approval"
    AssistantState.SUCCESS -> "Done"
    AssistantState.ERROR -> "Error"
}

fun riskLevelColor(risk: RiskLevel): Color = when (risk) {
    RiskLevel.LOW -> AnsuColors.SignalMint
    RiskLevel.MEDIUM -> AnsuColors.ElectricCyan
    RiskLevel.HIGH -> AnsuColors.SignalAmber
    RiskLevel.BLOCKED -> AnsuColors.SignalRose
}

fun roleColor(role: AgentRole): Color = when (role) {
    AgentRole.ORCHESTRATOR -> AnsuColors.NeuralViolet
    AgentRole.SCREEN -> AnsuColors.ElectricCyan
    AgentRole.BROWSER -> Color(0xFF38BDF8)
    AgentRole.CODER -> AnsuColors.SignalMint
    AgentRole.MEMORY -> Color(0xFFE879F9)
    AgentRole.PHONE -> Color(0xFF60A5FA)
    AgentRole.FILES -> Color(0xFF2DD4BF)
    AgentRole.DOCS -> Color(0xFF818CF8)
    AgentRole.SAFETY -> AnsuColors.SignalAmber
}

@Composable
fun EmptyStatePanel(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    accent: Color = AnsuColors.ElectricCyan
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(28.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = AnsuColors.TextSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = AnsuColors.TextSecondary
                )
            }
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailing()
        }
    }
}
