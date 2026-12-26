package com.twtrubiks.treesay

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.io.IOException

/**
 * 手機上的 [Sql]：App 私有空間裡的 `treesay.db`。表的建立與升級由 [Diary] 負責（`CREATE TABLE IF NOT EXISTS`），
 * 這裡只管開檔。`allowBackup="false"`，整本日記不會被系統自動備份到雲端。
 */
class AndroidSql(context: Context, name: String = NAME) : Sql {
    private val file: File = context.getDatabasePath(name)

    /** 壞掉而換下來的日記本，改名留在旁邊的那幾份。 */
    fun damagedCopies(): List<String> =
        file.parentFile?.list { _, n -> n.startsWith(file.name + DAMAGED) && !n.endsWith(JOURNAL) }.orEmpty().sorted()

    // 發現檔案壞了的時候，系統預設是直接刪掉、換一本空的，一聲不吭
    private val helper = object : SQLiteOpenHelper(context, name, null, 1, { db -> keepDamaged(db) }) {
        // 開著的途中才發現壞了、換成空的一本時，沒有人會再替它建表
        override fun onCreate(db: SQLiteDatabase) = Diary.SCHEMA.forEach(db::execSQL)

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }.apply {
        // 不用 WAL（Android 9 預設會偷偷開）：沒有寫到一半的 transaction 時，主檔本身就是完整的，備份抄一個檔就夠
        setWriteAheadLoggingEnabled(false)
    }

    // 打開的那一刻才發現檔案壞了：換成空的一本之後，Android 9 還會拿剛關掉的那一本繼續用，丟出來的不是 SQLiteException。
    // 再開一次就是新的那一本；真的打不開（沒空間）的話，第二次一樣會丟，由 [speakable] 說原因
    private val db: SQLiteDatabase
        get() = try {
            helper.writableDatabase
        } catch (e: RuntimeException) {
            helper.writableDatabase
        }

    private fun keepDamaged(db: SQLiteDatabase) {
        runCatching { db.close() }
        val copy = file.path + DAMAGED + System.currentTimeMillis()
        for (part in listOf("", JOURNAL)) File(file.path + part).renameTo(File(copy + part))
    }

    override fun execute(sql: String, vararg args: Any?) = speakable { db.execSQL(sql, args) }

    override fun query(sql: String, vararg args: Any): List<Row> = speakable {
        db.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(Row((0 until cursor.columnCount).associate { cursor.getColumnName(it) to cursor.value(it) }))
                }
            }
        }
    }

    /** 手機沒空間、資料庫出狀況時丟的例外，換成畫面上本來就會接住的那一種：說得出原因，不閃退。 */
    private inline fun <T> speakable(block: () -> T): T = try {
        block()
    } catch (e: SQLiteFullException) {
        throw TreeSayException(Diary.NO_SPACE, TreeSayException.Kind.ASLEEP, e)
    } catch (e: SQLiteException) {
        throw TreeSayException(Diary.TREE_ASLEEP, TreeSayException.Kind.ASLEEP, e)
    }

    private fun Cursor.value(i: Int): Any? = when (getType(i)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> getLong(i)
        Cursor.FIELD_TYPE_FLOAT -> getDouble(i)
        Cursor.FIELD_TYPE_BLOB -> getBlob(i)
        else -> getString(i)
    }

    override fun <T> transaction(block: () -> T): T = speakable {
        val db = db
        db.beginTransaction()
        val result = try {
            block().also { db.setTransactionSuccessful() }
        } catch (e: Throwable) {
            // 沒空間時 SQLite 可能已經自己 rollback 了，再收一次會丟別的例外，蓋掉真正的原因
            runCatching { db.endTransaction() }
            throw e
        }
        db.endTransaction()
        result
    }

    /**
     * Android 9 的 SQLite 沒有 `VACUUM INTO`，直接抄整個檔案。抄的這段時間握著一個 exclusive transaction，
     * 沒有人能寫進來，抄到的不會是寫到一半的頁面。
     */
    override fun backup(suffix: String): String {
        val dest = File(file.parentFile, file.name + suffix)
        try {
            transaction { file.copyTo(dest, overwrite = true) }
        } catch (e: IOException) {
            dest.delete()
            throw TreeSayException(Diary.NO_SPACE, TreeSayException.Kind.ASLEEP, e)
        }
        return dest.absolutePath
    }

    companion object {
        const val NAME = "treesay.db"
        private const val DAMAGED = ".damaged-"
        private const val JOURNAL = "-journal"
    }
}
