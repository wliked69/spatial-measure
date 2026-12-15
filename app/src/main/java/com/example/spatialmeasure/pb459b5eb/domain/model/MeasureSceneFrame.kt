package com.example.spatialmeasure.pb459b5eb.domain.model

/** One readout attachment per saved contour, not one per segment. */
data class CompletedPath(val ink: LineInk, val record: SavedMeasurement)

/** Null recordId selects the current draft. Indices are local to one path. */
data class PathVertex(val recordId: Long?, val index: Int)

data class VertexEdit(val vertex: PathVertex, val epoch: Long, val mode: MeasureMode,
    val original: List<Vec3>, val position: Vec3)

/** Rapid world updates are separate from the low-rate, formatted Compose state. */
data class MeasureSceneFrame(
    val atMs: Long = 0,
    val epoch: Long = 0,
    val head: TransformPose? = null,
    val leftWrist: TransformPose? = null,
    val leftController: TransformPose? = null,
    val placement: PanelPlacement = PanelPlacement.FIXED,
    val mode: MeasureMode = MeasureMode.DISTANCE,
    val unit: MeasureUnit = MeasureUnit.M,
    val points: List<Vec3> = emptyList(),
    val aim: LiveAimSnapshot? = null,
    val lines: List<Span> = emptyList(),
    val nextInk: LineInk? = LineInk.MINT,
    val handle: Handle? = null,
    val secondHandle: Handle? = null,
    val gripBodyHeightDp: Int = 0,
    val gazeOnPoint: Boolean = false,
    val draftLocked: Boolean = false,
    val lockProgress: Float = 0f,
    val completedPaths: List<CompletedPath> = emptyList(),
    val previewSegment: Boolean = true,
    val highlightedVertex: PathVertex? = null,
) {
    // Visual closure is a property of the contour, not of a successful area calculation.
    val closeConfirmed get() = mode == MeasureMode.AREA && points.size >= 3
    val closePreview get() = mode == MeasureMode.AREA && points.size >= 2
}
