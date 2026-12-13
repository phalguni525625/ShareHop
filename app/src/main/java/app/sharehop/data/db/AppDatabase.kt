package app.sharehop.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [ServerEntity::class, FavoriteEntity::class, JobEntity::class, SourceEntity::class, ItemEntity::class],
    version = 1, exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun serverDao(): ServerDao
    abstract fun favoriteDao(): FavoriteDao
    abstract fun transferDao(): TransferDao
}
