/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */
package moe.rukamori.archivetune.shared

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/** MikoLyricsTransition container hosting the full Android 16 Lyrics screen. */
@Composable
internal fun AndroidLyricsOverlay(
    controller: MusicController,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onQueueClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "mikoLyricsTransition",
    )
    val p = progress.coerceIn(0f, 1f)
    if (expanded || p > .001f) {
        Box(
            modifier.fillMaxSize()
                .graphicsLayer { alpha = p }
                .background(Color.Black.copy(alpha = .28f * p)),
        ) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(.5f, 1f)
                        scaleX = .92f + .08f * p
                        scaleY = .78f + .22f * p
                        alpha = .2f + .8f * p
                        translationY = size.height * .16f * (1f - p)
                    }
                    .clip(RoundedCornerShape(32.dp * (1f - p))),
            ) {
                AndroidLyricsScreen(
                    controller = controller,
                    onDismiss = { onExpandedChange(false) },
                    onQueueClick = onQueueClick,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
