package com.resyst.qscan.data.local.db

/** Plain SQL statements for Room migrations, kept free of Android types so they are unit-testable. */
object MigrationSql {
    /** v2 -> v3: split-block index and user-edited flag on question pages. */
    val MIGRATION_2_3: List<String> = listOf(
        "ALTER TABLE question_pages ADD COLUMN blockIndex INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE question_pages ADD COLUMN userEdited INTEGER NOT NULL DEFAULT 0"
    )

    /** v3 -> v4: serialized post-OCR word corrections for highlighting. */
    val MIGRATION_3_4: List<String> = listOf(
        "ALTER TABLE question_pages ADD COLUMN correctionsSerialized TEXT NOT NULL DEFAULT ''"
    )

    /** v4 -> v5: Moodle question number and marks read from the photo's info box. */
    val MIGRATION_4_5: List<String> = listOf(
        "ALTER TABLE question_pages ADD COLUMN sourceQuestionNumber INTEGER",
        "ALTER TABLE question_pages ADD COLUMN sourceMarks TEXT NOT NULL DEFAULT ''"
    )
}
