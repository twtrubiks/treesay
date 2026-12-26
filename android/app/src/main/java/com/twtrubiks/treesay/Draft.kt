package com.twtrubiks.treesay

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.UUID
import kotlin.reflect.KProperty

/**
 * 還沒送出的東西：打到一半的話、挑好的照片、改到一半的那則，還有正在回應的問題、按過「先不想」的那一題。
 *
 * 整個 App 共用一份（[AppContainer.draft]），不放在首頁裡——首頁一離開畫面就整個拆掉。每改一次就跟著存進手機：
 * 從最近使用清單把 App 滑掉、手機沒電，系統都不會替畫面留東西，打到一半的字只能靠自己記得。
 */
class Draft(context: Context) {
    private val prefs = context.getSharedPreferences("draft", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    private val photoDir = File(context.filesDir, "draft")

    var input: String by Kept(prefs, "input", "")
    var editingId: String? by Kept(prefs, "editing_id", null)
    var editText: String by Kept(prefs, "edit_text", "")

    /** 挑好的照片，是 [photoFile] 的檔名。 */
    var photo: String? by Kept(prefs, "photo", null)
        private set

    /** 照片放在雲端相簿時要等它下載，這段時間告訴使用者有在拿。 */
    var takingPhoto by mutableStateOf(false)
        private set

    // 記的是哪一天的問題，不是「有沒有」：隔天換了一題就對不上，自己失效
    private var answeringOn: String? by Kept(prefs, "answering_on", null)
    private var hiddenOn: String? by Kept(prefs, "hidden_on", null)

    /** 一次只收一份。跟著草稿走、不跟著首頁：照片存到一半切頁再回來按一次，不能變成兩則。 */
    val sending = Mutex()

    private val taking = Mutex()
    private val copying = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var coming: CompletableDeferred<String?>? = null

    fun isAnswering(day: LocalDate) = answeringOn == day.toString()

    fun answer(day: LocalDate) {
        answeringOn = day.toString()
    }

    fun stopAnswering() {
        answeringOn = null
    }

    fun isHidden(day: LocalDate) = hiddenOn == day.toString()

    fun hideQuestion(day: LocalDate) {
        hiddenOn = day.toString()
    }

    fun photoFile(name: String) = File(photoDir, name)

    /**
     * 把挑好的照片抄一份進來，抄好才換掉原本那張。不能只記著它在哪：系統給的讀取權限只到 App 這次關掉為止，
     * 切出去一陣子、App 被系統收掉，回來就讀不到了。
     */
    @Throws(IOException::class)
    suspend fun takePhoto(uri: Uri) = taking.withLock {
        takingPhoto = true
        val arriving = CompletableDeferred<String?>()
        coming = arriving
        try {
            // 不在這裡直接抄：卡在雲端那頭的下載停不下來，不等它了的時候只能放它自己去跑
            copying.launch {
                try {
                    val name = copy(uri)
                    if (!arriving.complete(name)) photoFile(name).delete()
                } catch (e: IOException) {
                    arriving.completeExceptionally(e)
                }
            }
            val taken = arriving.await() ?: return@withLock
            photo = taken
            withContext(Dispatchers.IO) { photoDir.listFiles()?.filter { it.name != taken }?.forEach(File::delete) }
        } finally {
            coming = null
            takingPhoto = false
        }
    }

    /** 不等那張照片了。 */
    fun giveUpPhoto() {
        coming?.complete(null)
    }

    /** 照片還在拿的話等它拿完：說的話和照片是同一則，不能字先走、照片落在後面。 */
    suspend fun photoTaken() = taking.withLock {}

    fun dropPhoto() {
        photo?.let { photoFile(it).delete() }
        photo = null
    }

    private fun copy(uri: Uri): String {
        val extension = when (resolver.getType(uri)) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/heic" -> "heic"
            "image/heif" -> "heif"
            else -> "jpg"
        }
        photoDir.mkdirs()
        val file = photoFile("${UUID.randomUUID()}.$extension")
        try {
            val source = resolver.openInputStream(uri) ?: throw IOException("讀不到 $uri")
            source.use { from -> file.outputStream().use { from.copyTo(it) } }
        } catch (e: Exception) {
            file.delete()
            // 照片來自別的 App（相簿、雲端硬碟），讀不到時丟什麼例外由它決定
            throw e as? IOException ?: IOException("讀不到 $uri", e)
        }
        return file.name
    }
}

/** 畫面跟著它變，值也跟著存進 [prefs]；存的時候不等磁碟。 */
private class Kept<T : String?>(private val prefs: SharedPreferences, private val key: String, default: T) {
    // default 不是 null 時讀出來的也不會是 null，所以轉型是安全的
    @Suppress("UNCHECKED_CAST")
    private var state by mutableStateOf(prefs.getString(key, default) as T)

    operator fun getValue(owner: Any, property: KProperty<*>): T = state

    operator fun setValue(owner: Any, property: KProperty<*>, value: T) {
        state = value
        prefs.edit { putString(key, value) }
    }
}
