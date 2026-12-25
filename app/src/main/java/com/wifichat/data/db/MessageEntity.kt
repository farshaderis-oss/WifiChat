package com.wifichat.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey val id: String,
    val senderId: String,
    val senderLabel: String,
    val type: String, // "text" | "code" | "file"
    val content: String, // Stored encrypted as "enc:v1:..."
    val fileId: String? = null,
    val fileName: String? = null,
    val fileSize: Long? = null,
    val fileMimeType: String? = null,
    val timestamp: Long,
    val editedAt: Long? = null,
    val deleted: Boolean = false
)
