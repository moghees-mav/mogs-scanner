package com.mogs.scanner.data.db.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A project row (spec 2.5). Pages cascade on delete. */
@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
)
