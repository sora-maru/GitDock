package io.github.soramaru.gitdock.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

enum class CheckStatus { IDLE, CHECKING, UPDATE_AVAILABLE, UP_TO_DATE, TRACK_ONLY, NO_RELEASE, ERROR }
enum class RepoSource { AUTO_SCAN, MANUAL }

@Entity(tableName = "tracked_repos")
data class TrackedRepoEntity(
    @PrimaryKey val repoKey: String,
    val owner: String,
    val repo: String,
    val displayName: String,
    val description: String = "",
    val avatarUrl: String = "",
    val packageName: String? = null,
    val installedVersionName: String? = null,
    val installedVersionCode: Long? = null,
    val latestTagName: String? = null,
    val latestReleaseName: String? = null,
    val latestReleaseBody: String? = null,
    val latestReleaseHtmlUrl: String? = null,
    val latestPublishedAt: String? = null,
    val latestAssetsJson: String = "[]",
    val releaseEtag: String? = null,
    val lastCheckedAt: Long = 0,
    val checkStatus: CheckStatus = CheckStatus.IDLE,
    val lastError: String? = null,
    val source: RepoSource,
    val addedAt: Long = System.currentTimeMillis(),
    val includePrerelease: Boolean = false,
    val autoLink: Boolean = true,
    val discoveredPackageName: String? = null,
)

@Entity(tableName = "ignored_discoveries")
data class IgnoredDiscoveryEntity(
    @PrimaryKey val packageName: String,
    val repoKey: String,
    val appName: String,
    val ignoredAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "release_cache", indices = [Index("repoKey")])
data class ReleaseCacheEntity(
    @PrimaryKey val id: String,
    val repoKey: String,
    val releaseId: Long,
    val tagName: String,
    val name: String?,
    val body: String?,
    val htmlUrl: String,
    val publishedAt: String?,
    val isPrerelease: Boolean,
    val assetsJson: String,
    val cachedAt: Long,
)

@Entity(tableName = "online_lookup_cache")
data class OnlineLookupCacheEntity(
    @PrimaryKey val packageName: String,
    val owner: String?,
    val repo: String?,
    val source: String,
    val checkedAt: Long,
)

@Dao
interface OnlineLookupCacheDao {
    @Query("SELECT * FROM online_lookup_cache WHERE packageName = :packageName")
    suspend fun get(packageName: String): OnlineLookupCacheEntity?
    @Upsert
    suspend fun save(item: OnlineLookupCacheEntity)
}

@Dao
interface TrackedRepoDao {
    @Query("SELECT * FROM tracked_repos ORDER BY addedAt DESC, repoKey")
    fun observeAll(): Flow<List<TrackedRepoEntity>>
    @Query("SELECT * FROM tracked_repos ORDER BY addedAt DESC, repoKey")
    suspend fun getAll(): List<TrackedRepoEntity>
    @Query("SELECT * FROM tracked_repos WHERE repoKey = :key")
    fun observe(key: String): Flow<TrackedRepoEntity?>
    @Query("SELECT * FROM tracked_repos WHERE repoKey = :key")
    suspend fun get(key: String): TrackedRepoEntity?
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(repo: TrackedRepoEntity): Long
    @Upsert
    suspend fun save(repo: TrackedRepoEntity)
    @Query("DELETE FROM tracked_repos WHERE repoKey = :key")
    suspend fun delete(key: String)
    @Query("UPDATE tracked_repos SET checkStatus = 'IDLE' WHERE checkStatus = 'CHECKING'")
    suspend fun clearInterruptedChecks()
}

@Dao
interface IgnoredDiscoveryDao {
    @Query("SELECT * FROM ignored_discoveries ORDER BY ignoredAt DESC")
    fun observeAll(): Flow<List<IgnoredDiscoveryEntity>>
    @Query("SELECT * FROM ignored_discoveries")
    suspend fun getAll(): List<IgnoredDiscoveryEntity>
    @Upsert
    suspend fun save(ignored: IgnoredDiscoveryEntity)
    @Query("DELETE FROM ignored_discoveries WHERE packageName = :name")
    suspend fun delete(name: String)
    @Query("DELETE FROM ignored_discoveries")
    suspend fun clear()
}

@Dao
interface ReleaseCacheDao {
    @Query("SELECT * FROM release_cache WHERE repoKey = :key ORDER BY publishedAt DESC, releaseId DESC LIMIT 15")
    fun observe(key: String): Flow<List<ReleaseCacheEntity>>
    @Upsert
    suspend fun save(releases: List<ReleaseCacheEntity>)
    @Query("DELETE FROM release_cache WHERE repoKey = :key")
    suspend fun delete(key: String)
}

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE tracked_repos ADD COLUMN discoveredPackageName TEXT")
        db.execSQL("UPDATE tracked_repos SET discoveredPackageName = packageName WHERE source = 'AUTO_SCAN' AND autoLink = 1")
    }
}

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS online_lookup_cache (packageName TEXT NOT NULL PRIMARY KEY, owner TEXT, repo TEXT, source TEXT NOT NULL, checkedAt INTEGER NOT NULL)")
    }
}

@Database(
    entities = [TrackedRepoEntity::class, IgnoredDiscoveryEntity::class, ReleaseCacheEntity::class, OnlineLookupCacheEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class GitDockDatabase : RoomDatabase() {
    abstract fun trackedRepos(): TrackedRepoDao
    abstract fun ignoredDiscoveries(): IgnoredDiscoveryDao
    abstract fun releaseCache(): ReleaseCacheDao
    abstract fun onlineLookupCache(): OnlineLookupCacheDao
}
