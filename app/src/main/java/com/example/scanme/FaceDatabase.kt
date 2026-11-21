package com.example.scanme

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "reference_faces")
data class ReferenceFaceEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    var personName: String,
    val photoUriString: String,
    val folderUriString: String,
    val embeddingCsv: String,
    val originalPhotoUriString: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "detection_records")
data class DetectionRecordEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val personName: String,
    val photoUriString: String,
    val confidence: Float,
    val timestamp: Long = System.currentTimeMillis()
)

data class PersonDetectionSummary(
    val personName: String,
    val photoUriString: String,
    val totalCount: Int,
    val lastTimestamp: Long
)

@Dao
interface FaceDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReferenceFace(face: ReferenceFaceEntity): Long

    @Query("SELECT * FROM reference_faces WHERE folderUriString = :folderUri")
    suspend fun getReferenceFacesForFolder(folderUri: String): List<ReferenceFaceEntity>

    @Query("SELECT COUNT(*) FROM reference_faces WHERE folderUriString = :folderUri")
    suspend fun countReferenceFaces(folderUri: String): Int

    @Query("DELETE FROM reference_faces WHERE folderUriString = :folderUri")
    suspend fun deleteReferenceFacesForFolder(folderUri: String)

    @Query("DELETE FROM reference_faces")
    suspend fun deleteAllReferenceFaces()

    @Query("UPDATE reference_faces SET personName = :newName WHERE personName = :oldName")
    suspend fun renamePerson(oldName: String, newName: String)

    @Query("UPDATE detection_records SET personName = :newName WHERE personName = :oldName")
    suspend fun renamePersonInDetections(oldName: String, newName: String)

    @Query("DELETE FROM reference_faces WHERE personName = :personName")
    suspend fun deletePerson(personName: String)

    @Query("DELETE FROM detection_records WHERE personName = :personName")
    suspend fun deletePersonDetections(personName: String)

    @Query("UPDATE reference_faces SET personName = :targetName WHERE personName IN (:oldNames)")
    suspend fun mergePeople(targetName: String, oldNames: List<String>)

    @Query("UPDATE detection_records SET personName = :targetName WHERE personName IN (:oldNames)")
    suspend fun mergePeopleInDetections(targetName: String, oldNames: List<String>)

    @Query("DELETE FROM reference_faces WHERE id = :id")
    suspend fun deleteReferenceFace(id: Long)

    @Query("UPDATE reference_faces SET personName = :newPersonName WHERE id = :id")
    suspend fun updateFacePersonName(id: Long, newPersonName: String)

    @Query("SELECT * FROM reference_faces ORDER BY id ASC")
    suspend fun getAllReferenceFaces(): List<ReferenceFaceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReferenceFaces(faces: List<ReferenceFaceEntity>)

    @Insert
    suspend fun insertDetectionRecord(record: DetectionRecordEntity): Long

    @Query("SELECT * FROM detection_records ORDER BY timestamp ASC")
    suspend fun getAllDetectionRecords(): List<DetectionRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDetectionRecords(records: List<DetectionRecordEntity>)

    @Query("SELECT * FROM detection_records ORDER BY timestamp DESC")
    fun getAllDetectionsFlow(): Flow<List<DetectionRecordEntity>>

    @Query("SELECT COUNT(*) FROM detection_records WHERE personName = :personName")
    suspend fun getDetectionCountForPerson(personName: String): Int

    @Query("SELECT personName, photoUriString, COUNT(*) as totalCount, MAX(timestamp) as lastTimestamp FROM detection_records GROUP BY personName ORDER BY lastTimestamp DESC")
    fun getPersonSummaryFlow(): Flow<List<PersonDetectionSummary>>

    @Query("DELETE FROM detection_records")
    suspend fun clearAllDetections()
}

@Database(
    entities = [ReferenceFaceEntity::class, DetectionRecordEntity::class],
    version = 2,
    exportSchema = false
)
abstract class FaceDatabase : RoomDatabase() {

    abstract fun faceDao(): FaceDao

    companion object {
        @Volatile
        private var INSTANCE: FaceDatabase? = null

        fun getInstance(context: Context): FaceDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    FaceDatabase::class.java,
                    "face_scanner.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
