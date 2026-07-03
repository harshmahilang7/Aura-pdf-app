package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "pdf_operations_history")
data class HistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val actionName: String,
    val originalFileName: String,
    val outputFileName: String,
    val outputFilePath: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isFavorite: Boolean = false
)
