package com.mogs.scanner.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * Metadata for one cached derived artifact (spec 2.5: keyed by `(pageId, revision, filterHash)`,
 * plus the artifact [kind]). The file itself lives under `cacheDir/derived/` and may be deleted by
 * the OS at any time; a missing file is a cache miss (ADR 008 section 7).
 */
@Entity(
    tableName = "derived_artifacts",
    primaryKeys = ["pageId", "revision", "filterHash", "kind"],
    foreignKeys = [
        ForeignKey(
            entity = PageEntity::class,
            parentColumns = ["id"],
            childColumns = ["pageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["lastUsedAt"], name = "index_derived_artifacts_lastUsedAt"),
        Index(value = ["pageId", "revision"], name = "index_derived_artifacts_pageId_revision"),
    ],
)
data class DerivedArtifactEntity(
    val pageId: String,
    val revision: Long,
    val filterHash: String,
    val kind: String,
    val path: String,
    val bytes: Long,
    val lastUsedAt: Long,
)
