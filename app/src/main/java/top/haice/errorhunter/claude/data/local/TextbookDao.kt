package top.haice.errorhunter.claude.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface TextbookDao {
    @Query("SELECT * FROM textbook ORDER BY term,seedRevision DESC,title")
    fun observeBooks():Flow<List<TextbookEntity>>
    @Query("SELECT * FROM textbook WHERE id=:id")
    suspend fun book(id:String):TextbookEntity?
    @Query("SELECT * FROM textbook WHERE fileHash=:hash")
    suspend fun byHash(hash:String):TextbookEntity?
    @Insert suspend fun insertBook(book:TextbookEntity)
    @Update suspend fun updateBook(book:TextbookEntity):Int
    @Query("SELECT * FROM textbook_chapter WHERE textbookId=:id ORDER BY orderNo")
    suspend fun chapters(id:String):List<TextbookChapterEntity>
    @Insert suspend fun insertChapters(chapters:List<TextbookChapterEntity>)
    @Update suspend fun updateChapter(chapter:TextbookChapterEntity):Int
    @Query("UPDATE textbook_mapping SET chapterCode=NULL WHERE textbookId=:book AND chapterCode=:code")
    suspend fun detachChapter(book:String,code:String):Int
    @Query("DELETE FROM textbook_chapter WHERE textbookId=:book AND id=:id")
    suspend fun deleteChapter(book:String,id:String):Int
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun insertMappings(mappings:List<TextbookMappingEntity>)
    @Query("SELECT * FROM textbook_mapping WHERE textbookId=:id ORDER BY startIndex,nodeId")
    suspend fun mappings(id:String):List<TextbookMappingEntity>
    @Query("SELECT * FROM textbook_mapping WHERE textbookId=:id AND nodeId=:node AND confirmed=1 ORDER BY startIndex")
    suspend fun links(id:String,node:String):List<TextbookMappingEntity>
    @Query("SELECT * FROM child_current_textbook WHERE childId=:child AND term=:term")
    suspend fun current(child:String,term:Int):CurrentTextbookEntity?
    @Upsert suspend fun setCurrent(row:CurrentTextbookEntity)
    @Query("DELETE FROM textbook_mapping WHERE id=:id AND textbookId=:book")
    suspend fun removeMapping(book:String,id:String):Int
}
