package com.youneshatti.jarboa.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Gesture handlers sit on the bubble so the rest of the chat is free to scroll or navigate back. */
@Composable
internal fun ReplyableMessage(
    onReply: (() -> Unit)?,
    content: @Composable (onLongPress: (() -> Unit)?) -> Unit,
) {
    if (onReply == null) {
        content(null)
        return
    }

    val reply by rememberUpdatedState(onReply)
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 44.dp.toPx() }
    val maximumOffset = with(LocalDensity.current) { 52.dp.toPx() }
    var drag by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf<Job?>(null) }
    var showActions by remember { mutableStateOf(false) }
    val openActions = { showActions = true }

    fun settleBubble() {
        settling?.cancel()
        settling = scope.launch {
            animate(
                initialValue = drag.coerceIn(0f, maximumOffset),
                targetValue = 0f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
            ) { value, _ -> drag = value }
        }
    }

    Box {
        ReplyArrow(
            modifier = Modifier.align(AbsoluteAlignment.CenterLeft).size(40.dp).graphicsLayer {
                alpha = (drag / threshold).coerceIn(0f, 1f)
            },
            color = Color.White,
        )
        Box(
            Modifier
                .pointerInput(haptic, threshold, maximumOffset) {
                    var gaveFeedback = false
                    detectHorizontalDragGestures(
                        onDragStart = {
                            settling?.cancel()
                            drag = 0f
                            gaveFeedback = false
                        },
                        onDragCancel = { settleBubble() },
                        onDragEnd = {
                            val shouldReply = drag >= threshold
                            settleBubble()
                            if (shouldReply) reply()
                        },
                        onHorizontalDrag = { _, distance ->
                            drag += distance
                            if (drag >= threshold && !gaveFeedback) {
                                haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                gaveFeedback = true
                            }
                        },
                    )
                }
                .pointerInput(haptic) {
                    detectTapGestures(onLongPress = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        openActions()
                    })
                }
                .semantics(mergeDescendants = true) {
                    customActions = listOf(CustomAccessibilityAction("Reply") { reply(); true })
                }
                .graphicsLayer { translationX = drag.coerceIn(0f, maximumOffset) },
        ) { content(openActions) }

        DropdownMenu(expanded = showActions, onDismissRequest = { showActions = false }) {
            DropdownMenuItem(
                text = { Text("Reply") },
                onClick = {
                    showActions = false
                    reply()
                },
            )
        }
    }
}

@Composable
private fun ReplyArrow(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val arrow = Path().apply {
            moveTo(size.width * 0.42f, size.height * 0.33f)
            lineTo(size.width * 0.25f, size.height * 0.50f)
            lineTo(size.width * 0.42f, size.height * 0.67f)
            moveTo(size.width * 0.25f, size.height * 0.50f)
            lineTo(size.width * 0.48f, size.height * 0.50f)
            quadraticTo(size.width * 0.73f, size.height * 0.50f, size.width * 0.75f, size.height * 0.67f)
        }
        drawPath(arrow, color, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun ReplyPreview(
    author: String,
    quote: String,
    modifier: Modifier = Modifier,
    onJump: (() -> Unit)? = null,
    onLongPress: (() -> Unit)? = null,
) {
    val color = LocalContentColor.current
    val jumpAction = if (onJump != null) {
        Modifier.combinedClickable(
            onClickLabel = "Jump to original message",
            onLongClickLabel = "Message actions",
            onLongClick = onLongPress,
            onClick = onJump,
        )
    } else Modifier
    Column(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.09f))
            .then(jumpAction)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(author, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            quote,
            style = MaterialTheme.typography.bodySmall.forChatContent(),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
