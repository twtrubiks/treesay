package com.twtrubiks.treesay

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.io.File
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

class TreeSayApplication : Application() {
    val container by lazy { AppContainer(this) }
}

val Context.container: AppContainer get() = (applicationContext as TreeSayApplication).container

/** 整個 App 共用的東西：日記本、API key、AI 設定、畫面動態。 */
class AppContainer(private val context: Context) {
    val keyStore = ApiKeyStore(context)
    val settings = AiSettingsStore(context)
    val motion = MotionStore(context)
    val photosDir = File(context.filesDir, "photos")

    /**
     * 還沒送出的東西。整個 App 共用同一份，不跟著畫面：轉螢幕、按返回鍵離開（Android 11 以前會整個關掉畫面）再打開，
     * 都接回這一份。各留各的話，存到一半轉螢幕，新畫面還原的是送出前的樣子，同一句會被收下兩次。
     */
    val draft by lazy { Draft(context) }

    /** 不跟著畫面走的工作（例如週報生成到一半使用者切走了），在這裡跑完。 */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 只給模擬器上的測試用：把 Claude 指到裝置上的假伺服器，CI 沒有真的 key 也能走完種樹。
     * 只有 debug 版認這個值，release 版永遠連 Anthropic。
     */
    @Volatile
    var claudeBaseUrlForTests: String? = null

    private val testBaseUrl get() = claudeBaseUrlForTests?.takeIf { debuggable }

    /** 拿一把 key 去敲門。會連網路，不要在主執行緒呼叫。 */
    fun checkKey(key: String): KeyCheck = ApiKeyCheck.check(key, testBaseUrl)

    private val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    private val sql by lazy { AndroidSql(context) }

    private val told by lazy { context.getSharedPreferences("damage", Context.MODE_PRIVATE) }

    /** 日記本壞過、換成了空的一本，而使用者還沒按「知道了」。 */
    fun damageToTell(): Boolean = sql.damagedCopies().any { !told.getBoolean(it, false) }

    fun damageTold() = told.edit { for (copy in sql.damagedCopies()) putBoolean(copy, true) }

    // 打開時才發現檔案壞了的話，第一次會失敗，那時已經換成空的一本：再開一次就好，不能閃退
    val diary: Diary by lazy { runCatching { openDiary() }.getOrElse { openDiary() } }

    private fun openDiary() =
        Diary(
            sql = sql,
            photosDir = photosDir,
            ai = { prompt, schema, images, purpose ->
                Claude(
                    apiKey = keyStore::get,
                    profile = settings::profile,
                    recordUsage = { diary.recordUsage(it) },
                    baseUrl = testBaseUrl,
                ).ask(prompt, schema, images, purpose)
            },
            prepareImage = PhotoPrep::prepare,
        ).also {
            // 沒空間時寫不進去：那天晚一點會自己逾期解開，不能讓整個 App 打不開
            runCatching { it.releaseInterruptedPlanting() }
        }

    private val reports = ConcurrentHashMap<LocalDate, Deferred<WeeklyResult>>()

    /** 週報。同一週同時只生成一次；使用者切走了也會生成完、存進快取。 */
    suspend fun report(weekStart: LocalDate): WeeklyResult {
        // LAZY：等放進表裡、有人 await 才開始跑，跑完時從表裡拿掉的那一下才不會搶在放進去之前
        val job = reports.computeIfAbsent(weekStart) {
            scope.async(start = CoroutineStart.LAZY) {
                try {
                    diary.report(weekStart)
                } finally {
                    reports.remove(weekStart)
                }
            }
        }
        return job.await()
    }
}
