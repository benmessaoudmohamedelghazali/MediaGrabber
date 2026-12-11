package com.mediahub.grabber

/** Pure, execution-time eligibility. Stale selections never restart done/active/canceled work. */
enum class QueueAction { RETRY, PAUSE, RESUME, CANCEL, REMOVE_HISTORY }
object QueueActions {
    fun eligible(job: Job, action: QueueAction): Boolean = when (action) {
        QueueAction.RETRY -> job.status == JobStatus.FAILED
        QueueAction.PAUSE -> job.status == JobStatus.QUEUED || job.status == JobStatus.RUNNING
        QueueAction.RESUME -> job.status == JobStatus.PAUSED
        QueueAction.CANCEL -> !job.isFinished
        QueueAction.REMOVE_HISTORY -> job.isFinished
    }
    fun apply(jobs: List<Job>, ids: Set<String>, action: QueueAction, now: Long): List<Job> = jobs.mapNotNull { job ->
        if (job.id !in ids || !eligible(job, action)) job else when (action) {
            QueueAction.RETRY -> job.copy(status = JobStatus.QUEUED, error = null, finishedAt = 0L,
                progress = 0f, eta = "", speed = "", savePending = job.savePending || job.mediaUri != null || job.error.orEmpty().startsWith("Saved "))
            QueueAction.PAUSE -> job.copy(status = JobStatus.PAUSED, eta = "", speed = "")
            QueueAction.RESUME -> job.copy(status = JobStatus.QUEUED, eta = "", speed = "")
            QueueAction.CANCEL -> job.copy(status = JobStatus.CANCELED, finishedAt = now, eta = "", speed = "")
            QueueAction.REMOVE_HISTORY -> null
        }
    }
}

/** Stable ID set; callers explicitly reset scope on filters/tabs so hidden items aren't acted on. */
class MediaSelection(initial: Collection<String> = emptyList()) {
    private val chosen = initial.toMutableSet()
    val ids: Set<String> get() = chosen.toSet()
    fun toggle(id: String) { if (!chosen.remove(id)) chosen.add(id) }
    fun all(visible: Collection<String>) { chosen.clear(); chosen.addAll(visible) }
    fun retain(existing: Collection<String>) { chosen.retainAll(existing.toSet()) }
    fun clear() = chosen.clear()
}

object TabNavigation {
    // Same order as the visible bottom bar: Grab, Browse, Gallery, Downloads.
    val order = listOf(0, 1, 3, 2)
    fun next(current: Int, step: Int): Int = order[(order.indexOf(current).coerceAtLeast(0) + step.coerceIn(-1, 1)).coerceIn(order.indices)]
    fun swipe(dx: Float, dy: Float, density: Float, rtl: Boolean): Int {
        val horizontal = kotlin.math.abs(dx)
        if (horizontal < 72f * density || horizontal < kotlin.math.abs(dy) * 1.8f) return 0
        return (if (dx < 0) 1 else -1) * (if (rtl) -1 else 1)
    }

    /**
     * Pure direction maths for the bottom-glass drag (Path B). The finger travels *with* the
     * content: dragging **right** (`dx > 0`) reveals the **previous** section, dragging **left**
     * (`dx < 0`) reveals the **next**. This is the inverse of the old `+dx ⇒ advance` logic that
     * shipped inverted in v3.9.2, fixed here once so it cannot be "fixed by eye" twice.
     *
     * Returns exactly one step (`-1` / `0` / `+1`): the sign of the offset, `0` below a fraction of
     * a tab width (no multi-section jumps), mirrored for RTL so the Arabic build reads correctly.
     *
     * @param dx finger displacement in px (rawX - startX)
     * @param tabWidth the width of one nav segment in px
     * @param rtl true when the container layout direction is RTL
     */
    fun navDragStep(dx: Float, tabWidth: Float, rtl: Boolean): Int {
        if (tabWidth <= 0f) return 0
        val threshold = tabWidth * 0.2f
        if (kotlin.math.abs(dx) < threshold) return 0
        val dir = if (dx > 0f) -1 else 1
        return if (rtl) -dir else dir
    }

    /**
     * Pure: snap a (possibly stale, possibly non-target) index to the nearest real drag target.
     *
     * NOTE: this must use [minByOrNull], not `minOfOrNull`. `minOfOrNull { |it - current| }`
     * returns the smallest *distance* (a number), not the element that produced it — which then
     * gets misused as an index and makes every non-zero screen resolve to target 0. That was the
     * "only screen 0 behaves" bug: from Browse a left drag did nothing, from Downloads a right
     * drag jumped. [minByOrNull] returns the *element* with the smallest distance.
     *
     * Ties resolve to the earlier target in [targets] (deterministic).
     */
    fun resolveNearestTarget(current: Int, targets: List<Int>): Int {
        if (targets.isEmpty()) return 0
        return targets.minByOrNull { kotlin.math.abs(it - current) } ?: targets.first()
    }

    /**
     * Pure: step from [current] to the adjacent drag target by *position* in the sorted [targets]
     * list, not by raw index arithmetic.
     *
     * NOTE: `targets.firstOrNull { it == current + step }` cannot step over an excluded index
     * (Gallery = 2): from Browse (1) a +1 step looks for index 2, which is excluded, so Browse↔
     * Downloads was unreachable. Stepping by list position — `targets[(indexOf(current) + step)
     * clamped to the list range]` — walks the real targets only, so each target can reach both
     * neighbours and the ends clamp instead of jumping.
     *
     * @param step the direction (±1, normally from [navDragStep]); any int is clamped at the ends.
     */
    fun stepTarget(current: Int, step: Int, targets: List<Int>): Int {
        if (targets.isEmpty()) return current
        return targets[(targets.indexOf(current).coerceAtLeast(0) + step).coerceIn(targets.indices)]
    }
}
