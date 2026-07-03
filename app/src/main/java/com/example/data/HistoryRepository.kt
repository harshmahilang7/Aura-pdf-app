package com.example.data

import kotlinx.coroutines.flow.Flow

class HistoryRepository(private val historyDao: HistoryDao) {
    val allHistory: Flow<List<HistoryEntity>> = historyDao.getAllHistory()

    suspend fun insert(entry: HistoryEntity) {
        historyDao.insertHistory(entry)
    }

    suspend fun deleteById(id: Int) {
        historyDao.deleteHistoryById(id)
    }

    suspend fun clearAll() {
        historyDao.clearAllHistory()
    }

    suspend fun updateFavorite(id: Int, isFav: Boolean) {
        historyDao.updateFavorite(id, isFav)
    }
}
