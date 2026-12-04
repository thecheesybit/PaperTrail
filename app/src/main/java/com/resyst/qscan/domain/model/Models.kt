package com.resyst.qscan.domain.model

/** Result state of OCR processing and confidence classification for a captured page. */
enum class ProcessingMode {
    PENDING,
    PROCESSING,
    TEXT_EXTRACTED,
    HYBRID_DIAGRAM,
    IMAGE_FALLBACK,
    FAILED
}

/** Visual enhancement filter applied during document image post-processing. */
enum class RelightFilter {
    ORIGINAL,
    DOCUMENT_CRISP,
    HIGH_CONTRAST_BW
}

/** Detected LMS or quiz question format for a parsed page. */
enum class QuestionType {
    SINGLE_CHOICE,
    MULTI_SELECT,
    TRUE_FALSE,
    SHORT_ANSWER,
    MATCHING_DROPDOWN,
    ESSAY_OR_CLOZE,
    UNKNOWN
}

/** Normalized 2D coordinate in [0f, 1f] image space. */
data class PointF2(
    val x: Float,
    val y: Float
)

/** Four-corner perspective crop quad in normalized coordinates. */
data class CropQuad(
    val topLeft: PointF2,
    val topRight: PointF2,
    val bottomRight: PointF2,
    val bottomLeft: PointF2
) {
    companion object {
        val FULL = CropQuad(
            topLeft = PointF2(0.04f, 0.04f),
            topRight = PointF2(0.96f, 0.04f),
            bottomRight = PointF2(0.96f, 0.96f),
            bottomLeft = PointF2(0.04f, 0.96f)
        )

        /** Exact identity quad (0..1): no crop at all. Used for screenshots/renders and undetected pages. */
        val NONE = CropQuad(
            topLeft = PointF2(0f, 0f),
            topRight = PointF2(1f, 0f),
            bottomRight = PointF2(1f, 1f),
            bottomLeft = PointF2(0f, 1f)
        )
    }
}

/** Axis-aligned pixel bounding box. */
data class RectBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

/** Single recognized OCR word (ML Kit element) with confidence in [0f, 1f] and bounding box. */
data class OcrWord(
    val text: String,
    val confidence: Float,
    val box: RectBox
)

/** Single recognized OCR text line with confidence in [0f, 1f] and bounding box. */
data class OcrLineResult(
    val text: String,
    val confidence: Float,
    val box: RectBox,
    /** Word-level elements in reading order; empty when the recognizer did not provide them. */
    val words: List<OcrWord> = emptyList()
)

/** A word the post-OCR corrector replaced: [original] is what the recognizer read. */
data class OcrCorrection(
    val original: String,
    val corrected: String,
    val confidence: Float
)

/** Full OCR recognition output for an image. */
data class OcrResult(
    val lines: List<OcrLineResult>,
    val fullText: String
)

/** Domain representation of a scanned question page inside a project. */
data class QuestionPage(
    val id: String,
    val projectId: String,
    val questionNumber: Int,
    val rawImagePath: String,
    val enhancedImagePath: String?,
    val diagramCropPath: String?,
    val cropQuad: CropQuad,
    val relightFilter: RelightFilter,
    val mode: ProcessingMode,
    val extractedQuestion: String,
    val extractedOptions: List<String>,
    val meanConfidence: Float,
    val minConfidence: Float,
    val decisionReason: String,
    val compressedSizeBytes: Long,
    val userOverrideMode: ProcessingMode? = null,
    val createdAtMs: Long,
    val questionType: QuestionType = QuestionType.SINGLE_CHOICE,
    val dropdownOptions: List<String> = emptyList(),
    val isBlurry: Boolean = false,
    val blurScore: Float = 0f,
    val perceptualHash: Long = 0L,
    /** Index of this page's question block within its (possibly multi-question) source photo. */
    val blockIndex: Int = 0,
    /** True when the user edited the text; cleared when OCR is re-run. */
    val userEdited: Boolean = false,
    /** Words the on-device spell corrector changed in [extractedQuestion]/[extractedOptions], in text order. */
    val corrections: List<OcrCorrection> = emptyList(),
    /** Moodle's own "Question N" read from the photo; drives PDF order and numbering when present. */
    val sourceQuestionNumber: Int? = null,
    /** Moodle "Marked out of" value as printed ("2.00"); empty when not visible. */
    val sourceMarks: String = ""
)

/** Domain representation of a scan project grouping multiple question pages. */
data class Project(
    val id: String,
    val name: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val photosRetained: Boolean,
    val pageCount: Int,
    val processedCount: Int
)

/** Metadata for a compiled output PDF saved to device storage. */
data class GeneratedPdf(
    val id: String,
    val projectId: String?,
    val title: String,
    val fileName: String,
    val publicUriString: String,
    val internalPath: String,
    val pageCount: Int,
    val sizeBytes: Long,
    val createdAtMs: Long
)
