package com.resyst.qscan.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Data access object for scan projects and aggregated page counts. */
@Dao
interface ProjectDao {

    @Query(
        """
        SELECT p.*, COUNT(qp.id) AS pageCount,
               SUM(CASE WHEN qp.mode IN ('TEXT_EXTRACTED','HYBRID_DIAGRAM','IMAGE_FALLBACK') THEN 1 ELSE 0 END) AS processedCount
        FROM projects p
        LEFT JOIN question_pages qp ON qp.projectId = p.id
        GROUP BY p.id
        ORDER BY p.updatedAtMs DESC
        """
    )
    fun observeProjectsWithStats(): Flow<List<ProjectWithStatsEntity>>

    @Query(
        """
        SELECT p.*, COUNT(qp.id) AS pageCount,
               SUM(CASE WHEN qp.mode IN ('TEXT_EXTRACTED','HYBRID_DIAGRAM','IMAGE_FALLBACK') THEN 1 ELSE 0 END) AS processedCount
        FROM projects p
        LEFT JOIN question_pages qp ON qp.projectId = p.id
        WHERE p.id = :projectId
        GROUP BY p.id
        """
    )
    fun observeProjectWithStats(projectId: String): Flow<ProjectWithStatsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(project: ProjectEntity)

    @Query("SELECT * FROM projects WHERE photosRetained = 1 ORDER BY updatedAtMs DESC")
    suspend fun getRetainedPhotoProjects(): List<ProjectEntity>

    @Query("UPDATE projects SET updatedAtMs = :updatedAtMs WHERE id = :projectId")
    suspend fun touchProject(projectId: String, updatedAtMs: Long)

    @Query("UPDATE projects SET photosRetained = :retained WHERE id = :projectId")
    suspend fun setPhotosRetained(projectId: String, retained: Boolean)

    @Query("SELECT * FROM projects WHERE id = :projectId LIMIT 1")
    suspend fun getById(projectId: String): ProjectEntity?

    @Query("DELETE FROM projects WHERE id = :projectId")
    suspend fun deleteById(projectId: String)
}

/** Data access object for question pages belonging to projects. */
@Dao
interface QuestionPageDao {

    @Query("SELECT * FROM question_pages WHERE projectId = :projectId ORDER BY questionNumber ASC")
    fun observePages(projectId: String): Flow<List<QuestionPageEntity>>

    @Query("SELECT * FROM question_pages WHERE projectId = :projectId ORDER BY questionNumber ASC")
    suspend fun getPagesSync(projectId: String): List<QuestionPageEntity>

    @Query("SELECT * FROM question_pages WHERE id = :pageId LIMIT 1")
    suspend fun getById(pageId: String): QuestionPageEntity?

    @Query("SELECT * FROM question_pages WHERE mode IN ('PENDING','PROCESSING') ORDER BY createdAtMs ASC")
    suspend fun getPendingPages(): List<QuestionPageEntity>

    @Query("SELECT COALESCE(MAX(questionNumber), 0) FROM question_pages WHERE projectId = :projectId")
    suspend fun getMaxQuestionNumber(projectId: String): Int

    @Query("SELECT perceptualHash FROM question_pages WHERE projectId = :projectId AND perceptualHash != 0")
    suspend fun getProjectHashes(projectId: String): List<Long>

    @Query("SELECT DISTINCT projectId FROM question_pages WHERE mode IN ('PENDING','PROCESSING')")
    suspend fun getProjectIdsWithBusyPages(): List<String>

    @Query("UPDATE question_pages SET mode = :mode, decisionReason = :reason WHERE id = :pageId")
    suspend fun setModeAndReason(pageId: String, mode: String, reason: String)

    /** Queues a page for re-OCR: clears the user-edited flag and corrections, keeping any override mode. */
    @Query("UPDATE question_pages SET mode = 'PENDING', decisionReason = :reason, userEdited = 0, correctionsSerialized = '' WHERE id = :pageId")
    suspend fun markPendingForReprocess(pageId: String, reason: String)

    @Query("UPDATE question_pages SET questionNumber = :questionNumber WHERE id = :pageId")
    suspend fun updateQuestionNumber(pageId: String, questionNumber: Int)

    @Query("UPDATE question_pages SET questionNumber = questionNumber + :delta WHERE projectId = :projectId AND questionNumber > :afterNumber")
    suspend fun shiftQuestionNumbers(projectId: String, afterNumber: Int, delta: Int)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(page: QuestionPageEntity)

    @Query("DELETE FROM question_pages WHERE id = :pageId")
    suspend fun deleteById(pageId: String)

    @Query("UPDATE question_pages SET rawImagePath = '', enhancedImagePath = NULL, diagramCropPath = NULL WHERE projectId = :projectId")
    suspend fun clearImagePathsForProject(projectId: String)
}

/** Data access object for exported PDF metadata records. */
@Dao
interface GeneratedPdfDao {

    @Query("SELECT * FROM generated_pdfs ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<GeneratedPdfEntity>>

    @Query("SELECT * FROM generated_pdfs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): GeneratedPdfEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pdf: GeneratedPdfEntity)

    @Query("DELETE FROM generated_pdfs WHERE id = :id")
    suspend fun deleteById(id: String)
}
