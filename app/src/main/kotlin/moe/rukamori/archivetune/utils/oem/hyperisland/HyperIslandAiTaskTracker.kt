/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package moe.rukamori.archivetune.utils.oem.hyperisland

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

sealed interface HyperIslandAiTaskState {
    data object Idle : HyperIslandAiTaskState

    data class Running(
        val taskId: String,
        val title: String,
        val stage: String,
        val progress: Float?,
    ) : HyperIslandAiTaskState

    data class Completed(
        val taskId: String,
        val title: String,
        val summary: String,
        val completedAtMs: Long = System.currentTimeMillis(),
    ) : HyperIslandAiTaskState

    data class Failed(
        val taskId: String,
        val title: String,
        val message: String,
        val failedAtMs: Long = System.currentTimeMillis(),
    ) : HyperIslandAiTaskState
}

/**
 * Process-wide tracker for background AI tasks (lyrics translation, AI translation, etc.)
 * observed by the HyperIsland coordinator alongside [AndroidLyricsAligner].
 */
@Singleton
class HyperIslandAiTaskTracker @Inject constructor() {
    private val _state = MutableStateFlow<HyperIslandAiTaskState>(HyperIslandAiTaskState.Idle)
    val state: StateFlow<HyperIslandAiTaskState> = _state.asStateFlow()

    fun reportProgress(
        taskId: String,
        title: String,
        stage: String,
        progress: Float? = null,
    ) {
        _state.value =
            HyperIslandAiTaskState.Running(
                taskId = taskId,
                title = title,
                stage = stage,
                progress = progress?.coerceIn(0f, 1f),
            )
    }

    fun reportCompleted(
        taskId: String,
        title: String,
        summary: String,
    ) {
        _state.value =
            HyperIslandAiTaskState.Completed(
                taskId = taskId,
                title = title,
                summary = summary,
            )
    }

    fun reportFailed(
        taskId: String,
        title: String,
        message: String,
    ) {
        _state.value =
            HyperIslandAiTaskState.Failed(
                taskId = taskId,
                title = title,
                message = message,
            )
    }

    fun clearIfMatches(taskId: String) {
        val current = _state.value
        val currentId =
            when (current) {
                is HyperIslandAiTaskState.Running -> current.taskId
                is HyperIslandAiTaskState.Completed -> current.taskId
                is HyperIslandAiTaskState.Failed -> current.taskId
                HyperIslandAiTaskState.Idle -> null
            }
        if (currentId == taskId) {
            _state.value = HyperIslandAiTaskState.Idle
        }
    }
}
