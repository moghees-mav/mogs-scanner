package com.mogs.scanner.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A page row (spec 2.5), with the two review flags the requirements need persisted
 * (ADR 008 section 3.2). [contourJson] and [filterSpecJson] are the encoded state; the column is
 * the storage representation, and the domain `Page` exposes the parsed values.
 */
@Entity(
    tableName = "pages",
    foreignKeys = [
        ForeignKey(
            entity = ProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["projectId", "orderIndex"], name = "index_pages_projectId_orderIndex"),
    ],
)
data class PageEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val originalPath: String,
    val contourJson: String,
    val filterSpecJson: String,
    val rotation: Int,
    val orderIndex: Int,
    val revision: Long,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "0") val contourNeedsReview: Boolean = false,
    @ColumnInfo(defaultValue = "0") val originalMissing: Boolean = false,
)
