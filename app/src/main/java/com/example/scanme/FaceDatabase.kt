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

@Entity(tableName = "registered_faces")
data class RegisteredFaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val personName: String,
    val photoUriString: String,
    val embeddingCsv: String,
    val createdAt: Long
) {
    fun asReferenceFace() = ReferenceFaceEntity(
        id = id,
        personName = personName,
        photoUriString = photoUriString,
        folderUriString = "enrolled",
        embeddingCsv = embeddingCsv,
        createdAt = createdAt
    )
}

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

    @Insert
    suspend fun insertRegisteredFace(face: RegisteredFaceEntity)

    @Query("SELECT * FROM registered_faces ORDER BY createdAt DESC, id DESC")
    suspend fun getRegisteredFaces(): List<RegisteredFaceEntity>

    @Query("DELETE FROM registered_faces WHERE id = :id")
    suspend fun deleteRegisteredFace(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReferenceFace(face: ReferenceFaceEntity): Long

    @Query("SELECT * FROM reference_faces WHERE folderUriString = :folderUri")
    suspend fun getReferenceFacesForFolder(folderUri: String): List<ReferenceFaceEntity>

    @Query("SELECT * FROM reference_faces WHERE folderUriString = :folderUri ORDER BY id")
    fun observeReferenceFacesForFolder(folderUri: String): Flow<List<ReferenceFaceEntity>>

    @Query("SELECT originalPhotoUriString FROM reference_faces WHERE photoUriString = :thumbnail AND originalPhotoUriString != '' LIMIT 1")
    suspend fun getOriginalPhotoUri(thumbnail: String): String?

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
    entities = [ReferenceFaceEntity::class, DetectionRecordEntity::class, RegisteredFaceEntity::class],
    version = 3,
    exportSchema = false
)
abstract class FaceDatabase : RoomDatabase() {

    abstract fun faceDao(): FaceDao

    companion object {
        @Volatile
        private var INSTANCE: FaceDatabase? = null

        private val registeredFaceMigration = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS registered_faces (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, personName TEXT NOT NULL, " +
                    "photoUriString TEXT NOT NULL, embeddingCsv TEXT NOT NULL, createdAt INTEGER NOT NULL)"
                )
            }
        }

        fun getInstance(context: Context): FaceDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    FaceDatabase::class.java,
                    "face_scanner.db"
                )
                    .addMigrations(registeredFaceMigration)
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}

/** Keeps distinct views of a person and filters out almost identical references. */
internal class ReferenceFaceDuplicates {
    private val embeddingsByPerson = mutableMapOf<String, MutableList<FloatArray>>()

    fun addIfDistinct(person: String, embedding: FloatArray): Boolean {
        val existing = embeddingsByPerson.getOrPut(person) { mutableListOf() }
        if (existing.any { similarity(it, embedding) >= THRESHOLD }) return false
        existing.add(embedding)
        return true
    }

    companion object {
        private const val THRESHOLD = 0.97f

        fun parse(csv: String): FloatArray? {
            val parts = csv.split(',')
            if (parts.size != 192) return null
            return FloatArray(parts.size) { index ->
                parts[index].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            }
        }

        private fun similarity(a: FloatArray, b: FloatArray): Float {
            // MobileFaceNet embeddings are normalized when generated.
            var dot = 0f
            for (i in a.indices) dot += a[i] * b[i]
            return dot
        }
    }
}
