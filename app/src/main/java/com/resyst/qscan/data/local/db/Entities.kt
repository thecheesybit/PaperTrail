package com.resyst.qscan.data.local.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.resyst.qscan.domain.model.CropQuad
import com.resyst.qscan.domain.model.GeneratedPdf
import com.resyst.qscan.domain.model.OcrCorrection
import com.resyst.qscan.domain.model.PointF2
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.Project
import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.model.QuestionType
import com.resyst.qscan.domain.model.RelightFilter

private const val OPTION_DELIMITER = "\u001F"
private const val CORRECTION_RECORD_DELIMITER = "\u001E"

/** Room entity representing a scan project. */
@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val photosRetained: Boolean
)

/** Room entity representing a captured question page within a project. */
@Entity(
    tableName = "question_pages",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class QuestionPageEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val questionNumber: Int,
    val rawImagePath: String,
    val enhancedImagePath: String?,
    val diagramCropPath: String?,
    val cropQuadSerialized: String,
    val relightFilter: String,
    val mode: String,
    val extractedQuestion: String,
    val extractedOptionsSerialized: String,
    val meanConfidence: Float,
    val minConfidence: Float,
    val decisionReason: String,
    val compressedSizeBytes: Long,
    val userOverrideMode: String?,
    val createdAtMs: Long,
    val questionType: String = QuestionType.SINGLE_CHOICE.name,
    val dropdownOptionsSerialized: String = "",
    val isBlurry: Boolean = false,
    val blurScore: Float = 0f,
    val perceptualHash: Long = 0L,
    val blockIndex: Int = 0,
    val userEdited: Boolean = false,
    val correctionsSerialized: String = "",
    /** Moodle's own "Question N" read from the info box on the photo; null when not visible. */
    val sourceQuestionNumber: Int? = null,
    /** Moodle "Marked out of" value as printed ("2.00"); empty when not visible. */
    val sourceMarks: String = ""
)

/** Room entity representing a compiled PDF output record. */
@Entity(tableName = "generated_pdfs")
data class GeneratedPdfEntity(
    @PrimaryKey val id: String,
    val projectId: String?,
    val title: String,
    val fileName: String,
    val publicUriString: String,
    val internalPath: String,
    val pageCount: Int,
    val sizeBytes: Long,
    val createdAtMs: Long
)

/** Projection combining a [ProjectEntity] with aggregated page statistics. */
data class ProjectWithStatsEntity(
    @Embedded val project: ProjectEntity,
    val pageCount: Int,
    val processedCount: Int
)

/** Maps a [ProjectWithStatsEntity] to the domain [Project] model. */
fun ProjectWithStatsEntity.toDomain(): Project = project.toDomain(
    pageCount = pageCount,
    processedCount = processedCount
)

/** Maps a [ProjectEntity] and page counts to the domain [Project] model. */
fun ProjectEntity.toDomain(pageCount: Int = 0, processedCount: Int = 0): Project = Project(
    id = id,
    name = name,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs,
    photosRetained = photosRetained,
    pageCount = pageCount,
    processedCount = processedCount
)

/** Maps a domain [Project] to a [ProjectEntity]. */
fun Project.toEntity(): ProjectEntity = ProjectEntity(
    id = id,
    name = name,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs,
    photosRetained = photosRetained
)

/** Maps a [QuestionPageEntity] to the domain [QuestionPage] model. */
fun QuestionPageEntity.toDomain(): QuestionPage = QuestionPage(
    id = id,
    projectId = projectId,
    questionNumber = questionNumber,
    rawImagePath = rawImagePath,
    enhancedImagePath = enhancedImagePath,
    diagramCropPath = diagramCropPath,
    cropQuad = deserializeCropQuad(cropQuadSerialized),
    relightFilter = runCatching { RelightFilter.valueOf(relightFilter) }
        .getOrDefault(RelightFilter.DOCUMENT_CRISP),
    mode = runCatching { ProcessingMode.valueOf(mode) }
        .getOrDefault(ProcessingMode.PENDING),
    extractedQuestion = extractedQuestion,
    extractedOptions = deserializeOptions(extractedOptionsSerialized),
    meanConfidence = meanConfidence,
    minConfidence = minConfidence,
    decisionReason = decisionReason,
    compressedSizeBytes = compressedSizeBytes,
    userOverrideMode = userOverrideMode?.let { raw ->
        runCatching { ProcessingMode.valueOf(raw) }.getOrNull()
    },
    createdAtMs = createdAtMs,
    questionType = runCatching { QuestionType.valueOf(questionType) }
        .getOrDefault(QuestionType.SINGLE_CHOICE),
    dropdownOptions = deserializeOptions(dropdownOptionsSerialized),
    isBlurry = isBlurry,
    blurScore = blurScore,
    perceptualHash = perceptualHash,
    blockIndex = blockIndex,
    userEdited = userEdited,
    corrections = deserializeCorrections(correctionsSerialized),
    sourceQuestionNumber = sourceQuestionNumber,
    sourceMarks = sourceMarks
)

/** Maps a domain [QuestionPage] to a [QuestionPageEntity]. */
fun QuestionPage.toEntity(): QuestionPageEntity = QuestionPageEntity(
    id = id,
    projectId = projectId,
    questionNumber = questionNumber,
    rawImagePath = rawImagePath,
    enhancedImagePath = enhancedImagePath,
    diagramCropPath = diagramCropPath,
    cropQuadSerialized = cropQuad.serialize(),
    relightFilter = relightFilter.name,
    mode = mode.name,
    extractedQuestion = extractedQuestion,
    extractedOptionsSerialized = optionsToSerializedString(extractedOptions),
    meanConfidence = meanConfidence,
    minConfidence = minConfidence,
    decisionReason = decisionReason,
    compressedSizeBytes = compressedSizeBytes,
    userOverrideMode = userOverrideMode?.name,
    createdAtMs = createdAtMs,
    questionType = questionType.name,
    dropdownOptionsSerialized = optionsToSerializedString(dropdownOptions),
    isBlurry = isBlurry,
    blurScore = blurScore,
    perceptualHash = perceptualHash,
    blockIndex = blockIndex,
    userEdited = userEdited,
    correctionsSerialized = correctionsToSerializedString(corrections),
    sourceQuestionNumber = sourceQuestionNumber,
    sourceMarks = sourceMarks
)

/** Maps a [GeneratedPdfEntity] to the domain [GeneratedPdf] model. */
fun GeneratedPdfEntity.toDomain(): GeneratedPdf = GeneratedPdf(
    id = id,
    projectId = projectId,
    title = title,
    fileName = fileName,
    publicUriString = publicUriString,
    internalPath = internalPath,
    pageCount = pageCount,
    sizeBytes = sizeBytes,
    createdAtMs = createdAtMs
)

/** Maps a domain [GeneratedPdf] to a [GeneratedPdfEntity]. */
fun GeneratedPdf.toEntity(): GeneratedPdfEntity = GeneratedPdfEntity(
    id = id,
    projectId = projectId,
    title = title,
    fileName = fileName,
    publicUriString = publicUriString,
    internalPath = internalPath,
    pageCount = pageCount,
    sizeBytes = sizeBytes,
    createdAtMs = createdAtMs
)

/** Serializes a [CropQuad] as 8 comma-separated normalized float coordinates. */
fun CropQuad.serialize(): String =
    "${topLeft.x},${topLeft.y},${topRight.x},${topRight.y},${bottomRight.x},${bottomRight.y},${bottomLeft.x},${bottomLeft.y}"

/** Deserializes a comma-separated 8-float string into a [CropQuad], falling back to [CropQuad.FULL]. */
fun deserializeCropQuad(serialized: String): CropQuad {
    val parts = serialized.split(",")
    if (parts.size != 8) return CropQuad.FULL
    val values = parts.mapNotNull { it.toFloatOrNull() }
    if (values.size != 8) return CropQuad.FULL
    return CropQuad(
        topLeft = PointF2(values[0], values[1]),
        topRight = PointF2(values[2], values[3]),
        bottomRight = PointF2(values[4], values[5]),
        bottomLeft = PointF2(values[6], values[7])
    )
}

/** Joins answer option strings using the unit separator delimiter. */
fun optionsToSerializedString(options: List<String>): String =
    options.joinToString(OPTION_DELIMITER)

/** Splits a serialized options string into a list of option strings. */
fun deserializeOptions(serialized: String): List<String> =
    if (serialized.isEmpty()) emptyList() else serialized.split(OPTION_DELIMITER)

/** Serializes [OcrCorrection] records using record/unit separator characters. */
fun correctionsToSerializedString(corrections: List<OcrCorrection>): String =
    corrections.joinToString(CORRECTION_RECORD_DELIMITER) {
        "${it.original}$OPTION_DELIMITER${it.corrected}$OPTION_DELIMITER${it.confidence}"
    }

/** Deserializes a serialized [OcrCorrection] list. */
fun deserializeCorrections(serialized: String): List<OcrCorrection> {
    if (serialized.isEmpty()) return emptyList()
    return serialized.split(CORRECTION_RECORD_DELIMITER).mapNotNull { record ->
        val parts = record.split(OPTION_DELIMITER)
        if (parts.size != 3) return@mapNotNull null
        OcrCorrection(
            original = parts[0],
            corrected = parts[1],
            confidence = parts[2].toFloatOrNull() ?: 0f
        )
    }
}
