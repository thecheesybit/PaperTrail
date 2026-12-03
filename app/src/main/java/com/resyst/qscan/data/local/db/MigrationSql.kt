package com.resyst.qscan.data.local.db

/** Plain SQL statements for Room migrations, kept free of Android types so they are unit-testable. */
object MigrationSql {
    /** v2 -> v3: split-block index and user-edited flag on question pages. */
    val MIGRATION_2_3: List<String> = listOf(
        "ALTER TABLE question_pages ADD COLUMN blockIndex INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE question_pages ADD COLUMN userEdited INTEGER NOT NULL DEFAULT 0"
    )
}
