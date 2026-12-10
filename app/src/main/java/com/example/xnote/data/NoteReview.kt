package com.example.xnote.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * 锁屏回顾列表：一条记录 = 该纪事被标记为「加入回顾」。
 *
 * 刻意不放在 notes 表上做字段：编辑保存、导入覆盖等多处会整条重建 Note(...)，
 * 新加的字段很容易在某条路径上被悄悄重置。单独成表后这些路径都碰不到它。
 * 纯本地概念，不进导出 ZIP（ExportNote 只拷贝 notes/blocks 的字段）。
 */
@Entity(tableName = "note_review")
data class NoteReview(
    @PrimaryKey
    val noteId: String,

    /** 加入回顾列表的时间 */
    val addedAt: Long = System.currentTimeMillis(),

    /** 上次被推送到锁屏的时间；0 = 从未推送过，轮播时最优先 */
    val lastShownAt: Long = 0L,

    val showCount: Int = 0
)

/** 轮播选取时用的候选行（只带选取需要的字段） */
data class ReviewCandidate(
    val noteId: String,
    val title: String,
    /** 所属标签页：从通知打开后返回首页时，要停在这条纪事所在的标签页 */
    val notebookId: String,
    val createdAt: Long,
    val lastShownAt: Long
)

@Dao
interface ReviewDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(review: NoteReview)

    @Query("DELETE FROM note_review WHERE noteId = :noteId")
    suspend fun remove(noteId: String)

    @Query("SELECT COUNT(*) FROM note_review WHERE noteId IN (:noteIds)")
    suspend fun countIn(noteIds: List<String>): Int

    /** 只取仍然存在的纪事；按上次展示时间升序，最久没看的排最前 */
    @Query("""
        SELECT r.noteId AS noteId, n.title AS title, n.notebookId AS notebookId, n.createdAt AS createdAt, r.lastShownAt AS lastShownAt
        FROM note_review r
        INNER JOIN notes n ON n.id = r.noteId
        ORDER BY r.lastShownAt ASC, r.addedAt ASC
    """)
    suspend fun candidates(): List<ReviewCandidate>

    @Query("SELECT COUNT(*) FROM note_review r INNER JOIN notes n ON n.id = r.noteId")
    suspend fun count(): Int

    @Query("UPDATE note_review SET lastShownAt = :shownAt, showCount = showCount + 1 WHERE noteId = :noteId")
    suspend fun markShown(noteId: String, shownAt: Long)

    @Query("SELECT text FROM note_blocks WHERE noteId = :noteId AND type = 'TEXT' ORDER BY `order` ASC")
    suspend fun textsOf(noteId: String): List<String?>
}
