package com.ankit.whatsyap

import android.content.Context
import androidx.room.*
import androidx.room.migration.AutoMigrationSpec
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

// Version 1 stored a formatted preview on each chat. It is now derived from Message.
@DeleteColumn(tableName = "Chat", columnName = "preview")
class DropStoredPreview : AutoMigrationSpec

@TypeConverters(MediaCodecRoom::class)
@Database(entities = [Chat::class, Message::class, Connection::class, Status::class, AccountAppearance::class, Contact::class,
    GroupReceipt::class], version = 10, autoMigrations = [
        AutoMigration(from = 1, to = 2, spec = DropStoredPreview::class), AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7)
    ])
abstract class AccountDatabase : RoomDatabase() {
    abstract fun store(): ChatStore
    abstract fun threads(): ThreadMerge

    companion object {
        // The generated index migration copies the entire message table. Adding
        // the index in place also keeps rowids stable for tied timestamps.
        private val upgrade4 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Chat ADD COLUMN pinAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE Chat ADD COLUMN muteAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE Chat ADD COLUMN archiveAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX index_Message_readState ON Message(readState)")
            }
        }

        private val upgrade7 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `Contact` (
                        `id` TEXT NOT NULL,
                        `alias` TEXT NOT NULL,
                        `savedName` TEXT NOT NULL,
                        `pushName` TEXT NOT NULL,
                        `verifiedName` TEXT NOT NULL,
                        `saved` INTEGER NOT NULL,
                        `savedAt` INTEGER NOT NULL,
                        `pushAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )"""
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_Contact_alias` ON `Contact` (`alias`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_Contact_saved_savedName` ON `Contact` (`saved`, `savedName`)")
                db.execSQL(
                    """INSERT OR IGNORE INTO `Contact`
                        (`id`, `alias`, `savedName`, `pushName`, `verifiedName`, `saved`, `savedAt`, `pushAt`)
                        SELECT `id`, '', `title`, '', '', 1, 0, 0 FROM `Chat`
                        WHERE `groupChat` = 0 AND `metadataOnly` = 1
                            AND `title` != '' AND `title` != `id` AND `title` NOT LIKE '+%'
                            AND (`id` LIKE '%@s.whatsapp.net' OR `id` LIKE '%@lid')"""
                )
            }
        }

        private val upgrade8 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Message ADD COLUMN starred INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE Message ADD COLUMN pinnedUntil INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE Message ADD COLUMN reactions TEXT NOT NULL DEFAULT ''")
            }
        }

        private val upgrade9 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (column in listOf("timer", "timerAt", "locked", "lockAt"))
                    db.execSQL("ALTER TABLE Chat ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE Message ADD COLUMN note TEXT NOT NULL DEFAULT ''")
                for (column in listOf("editedAt", "forwarded", "hidden"))
                    db.execSQL("ALTER TABLE Message ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `GroupReceipt` (`chatId` TEXT NOT NULL, `id` TEXT NOT NULL,
                        `member` TEXT NOT NULL, `deliveredAt` INTEGER NOT NULL, `readAt` INTEGER NOT NULL,
                        PRIMARY KEY(`chatId`, `id`, `member`),
                        FOREIGN KEY(`chatId`, `id`) REFERENCES `Message`(`chatId`, `id`)
                        ON UPDATE CASCADE ON DELETE CASCADE )"""
                )
            }
        }

        fun open(context: Context, account: Account): AccountDatabase {
            require(account.id.matches(Regex("[a-z0-9-]+")))
            return Room.databaseBuilder(context.applicationContext, AccountDatabase::class.java,
                "preview-${account.id}.db").addMigrations(upgrade4, upgrade7, upgrade8, upgrade9).build()
        }
    }
}
