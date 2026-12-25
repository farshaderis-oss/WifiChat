package com.wifichat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE deleted = 0 ORDER BY timestamp ASC")
    fun observeActiveMessages(): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE deleted = 0 ORDER BY timestamp ASC")
    suspend fun getActiveMessages(): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE fileId = :fileId AND deleted = 0 LIMIT 1")
    suspend fun getByFileId(fileId: String): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: MessageEntity)

    @Query("UPDATE messages SET content = :content, type = :type, editedAt = :editedAt WHERE id = :id AND deleted = 0")
    suspend fun updateContent(id: String, content: String, type: String, editedAt: Long): Int

    @Query("UPDATE messages SET deleted = 1, editedAt = :deletedAt WHERE id = :id")
    suspend fun softDelete(id: String, deletedAt: Long): Int

    @Query("UPDATE messages SET deleted = 1, editedAt = :deletedAt")
    suspend fun softDeleteAll(deletedAt: Long): Int
}
