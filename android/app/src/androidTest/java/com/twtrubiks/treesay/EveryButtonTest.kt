package com.twtrubiks.treesay

import android.net.Uri
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * 別的測試沒按到的按鈕，每一顆都按一次；還有手機本身出狀況的時候：照片在雲端下不來、日記本壞掉、斷網。不錄影。
 *
 * 每一段都從剛裝好的樣子開始：`record.sh` 一段跑一次 `am instrument`，段與段之間 `pm clear`。
 */
@RunWith(AndroidJUnit4::class)
class EveryButtonTest : UiTest() {
    @get:Rule
    val claude = ScriptedClaude(container)

    private val today: LocalDate = TreeDay.effectiveDate(LocalDateTime.now())

    @After
    fun restorePhone() {
        shell("cmd uimode night no")
        online(true)
    }

    /** 首頁：不回應這一題、拿掉照片、不等照片、不改了、連點兩下種樹。 */
    @Test
    fun homeButtons() {
        openFromLauncher(fresh = true)
        waitFor(By.text("聊聊這個"), timeout = 30_000).click()
        waitFor(By.text("正在回應"))
        hideKeyboard()
        find(By.desc("不回應這一題")).click()
        assertGone(By.text("正在回應"))

        val picked = File(context.cacheDir, "picked.jpg").apply { writeBytes(galleryPhoto()) }
        runBlocking { container.draft.takePhoto(Uri.fromFile(picked)) }
        find(By.desc("拿掉照片")).click()
        assertGone(By.desc("拿掉照片"))
        assertNull(container.draft.photo)
        assertEquals("拿掉的照片不留檔案", emptyList<String>(), draftPhotos())

        send("第一句")
        hideKeyboard()
        beside("✎", "第一句").click()
        fill(By.res("edit_input"), "改壞了")
        hideKeyboard()
        find(By.text("不改了")).click()
        assertGone(By.res("edit_input"))
        assertEquals(listOf("第一句"), messages())
        // 再打開來改，是原本那句，不是剛剛放棄的
        beside("✎", "第一句").click()
        assertEquals("第一句", find(By.res("edit_input")).text)
        hideKeyboard()
        find(By.text("不改了")).click()
        assertGone(By.res("edit_input"))

        // 照片放在雲端相簿、一直下不來（具名管道：打開之後沒有人寫，就一直等）
        val cloud = File(context.cacheDir, "cloud.jpg").apply { delete() }
        Os.mkfifo(cloud.path, "600".toInt(8))
        container.scope.launch { container.draft.takePhoto(Uri.fromFile(cloud)) }
        waitFor(By.text("照片正在過來……"))
        type("配照片的那句")
        hideKeyboard()
        find(By.text("丟給樹")).click()
        pause(1500)
        assertEquals("照片還沒到，字不能自己先走", listOf("第一句"), messages())
        // 等的時候別的事都還能做
        beside("✎", "第一句").click()
        fill(By.res("edit_input"), "第一句，改過了")
        hideKeyboard()
        find(By.text("改好")).click()
        waitUntil { messages() == listOf("第一句，改過了") }
        reveal(By.text(PLANT), Direction.UP).click()
        waitFor(By.textContains("照片還在過來的路上"))
        screenshot("tap-01-photo-coming")
        find(By.desc("不等這張照片")).click()
        waitUntil { messages() == listOf("第一句，改過了", "配照片的那句") }
        assertNull(container.diary.today().day.messages.last().photo)
        assertGone(By.text("照片正在過來……"))
        // 雲端那頭後來才有回應：已經說了不等，不能又冒出來
        RandomAccessFile(cloud, "rw").close()
        pause(1500)
        assertNull(container.draft.photo)
        assertEquals(emptyList<String>(), draftPhotos())
        assertFalse(device.hasObject(By.desc("拿掉照片")))

        // 沒有 key，心急連點兩下：要 key 的畫面只開一層，按一次就回得來；沒送出的那句先收下
        type("還沒送出的那句")
        hideKeyboard()
        reveal(By.text(PLANT), Direction.UP)
        doubleTap(By.text(PLANT))
        waitFor(By.text("讓樹連上森林"))
        pause(1500)
        reveal(By.text("先不用了，回去繼續寫")).click()
        waitFor(By.res("composer_input"))
        pause()
        assertFalse("要 key 的畫面疊了兩層", device.hasObject(By.text("讓樹連上森林")))
        assertEquals(listOf("第一句，改過了", "配照片的那句", "還沒送出的那句"), messages())
        assertTrue(find(By.res("composer_input")).text.isNullOrEmpty())
    }

    /** 設定：給 key、換一把、先不換、清除；每一個模型和 effort 都選一次，選了什麼就真的用什麼去種。手機開著深色模式。 */
    @Test
    fun settingsButtons() {
        shell("cmd uimode night yes")
        openFromLauncher(fresh = true)
        waitFor(By.res("composer_input"), timeout = 30_000)
        pause(1500)
        screenshot("tap-02-dark-home")
        find(By.text("設定")).click()

        find(By.text("連上森林")).click()
        waitFor(By.text("讓樹連上森林"))
        reveal(By.text("先不用了，回去繼續寫")).click()
        waitFor(By.text("設定"))
        assertNull(container.keyStore.get())

        doubleTap(By.text("連上森林"))
        waitFor(By.text("讓樹連上森林"))
        pause(1000)
        giveKey("sk-ant-every-button-1111")
        waitFor(By.textContains("目前這把"))

        find(By.text("換一把")).click()
        waitFor(By.text("換一把 API key"))
        screenshot("tap-03-dark-replace-key")
        reveal(By.text("先不換了")).click()
        waitFor(By.textContains("目前這把"))
        assertEquals("sk-ant-every-button-1111", container.keyStore.get())
        find(By.text("換一把")).click()
        waitFor(By.text("換一把 API key"))
        giveKey("sk-ant-every-button-2222")
        waitFor(By.textContains("目前這把"))
        assertEquals("sk-ant-every-button-2222", container.keyStore.get())

        find(By.text("清除這把 key")).click()
        waitFor(By.text("清除這把 key？"))
        pause()
        screenshot("tap-04-dark-clear-key")
        clickWhenStill(By.text("留著"))
        assertGone(By.text("清除這把 key？"))
        assertEquals("sk-ant-every-button-2222", container.keyStore.get())

        for (purpose in Purpose.entries) {
            for (model in AiProfiles.MODELS) {
                reveal(By.res("${purpose.key}_model_${model.id}")).click()
                waitUntil { container.settings.profile(purpose).model == model.id }
            }
            for (effort in AiProfiles.EFFORTS) {
                reveal(By.res("${purpose.key}_effort_$effort")).click()
                waitUntil { container.settings.profile(purpose).effort == effort }
            }
        }
        val chosen = AiProfile(AiProfiles.MODELS.last().id, AiProfiles.EFFORTS.last())
        for (purpose in Purpose.entries) assertEquals(chosen, container.settings.profile(purpose))
        reveal(By.text("看看每個月花了多少 →"))
        doubleTap(By.text("看看每個月花了多少 →"))
        waitFor(By.text("AI 費用"))
        pause()
        find(By.text("← 回去")).click()
        waitFor(By.text("設定"))
        pause()
        assertFalse("費用那一頁疊了兩層", device.hasObject(By.text("AI 費用")))
        for (pref in listOf(MotionPref.OFF, MotionPref.SYSTEM, MotionPref.ON)) {
            reveal(By.res("motion_${pref.key}")).click()
            waitUntil { container.motion.get() == pref }
        }
        screenshot("tap-05-dark-choices")

        reveal(By.text("← 回去"), Direction.UP).click()
        waitFor(By.res("composer_input"))
        send("換個模型試試")
        hideKeyboard()
        claude.reply(HAPPY)
        reveal(By.text(PLANT), Direction.UP).click()
        closeReply()
        val body = claude.requests.single()
        assertEquals(chosen, AiProfile(body["model"].asText(), body["output_config"]["effort"].asText()))
        screenshot("tap-06-dark-planted")

        reveal(By.text("設定"), Direction.UP).click()
        find(By.text("清除這把 key")).click()
        find(By.text("清除")).click()
        waitFor(By.text("連上森林"))
        assertNull(container.keyStore.get())
    }

    /** 等得不耐煩，「再種一次」連按好幾下：不會多花錢。種完到森林、那一天、週報走一圈，每條回來的路都按過。 */
    @Test
    fun waitingAndLookingBack() {
        container.keyStore.save("sk-ant-every-button-3333")
        val missed = today.minusDays(3)
        val lastWeek = today.minusDays(today.dayOfWeek.value + 6L)
        container.diary.import(
            """{"days": [{"date": "$missed", "status": "collecting",
                "messages": [{"content": "那天忘了按種樹", "created_at": "${missed}T19:00:00+08:00"}]}],
                "weekly_reports": [{"week_start": "$lastWeek", "created_at": "${lastWeek.plusDays(7)}T09:00:00+08:00",
                "report": {"good_things": ["睡了一次好覺"], "bad_things": [], "keywords": ["睡覺"], "advice": "慢慢來。"}}]}""",
        )
        openFromLauncher(fresh = true)
        waitFor(By.res("composer_input"), timeout = 30_000)
        assertFalse("過了窗口的那天不邀請補種", device.hasObject(By.textContains("說的話還放著")))
        send("今天把書架整理好了")
        hideKeyboard()
        claude.reply(HAPPY, delaySeconds = 15)
        reveal(By.text(PLANT), Direction.UP).click()
        waitUntil(timeout = 20_000) { claude.requests.size == 1 }
        repeat(3) {
            find(By.text("等太久了嗎？再種一次")).click()
            pause()
        }
        // 樹還在長的時候按返回鍵：不會離開
        device.pressBack()
        pause()
        assertTrue(device.hasObject(By.text("樹正在慢慢長大……")))
        closeReply()
        assertEquals("按幾次都只種一次、只花一次錢", 1, claude.requests.size)
        assertEquals((2400 * 4 + 900 * 20) / 1e6, container.diary.usage().months.single().plantUsd, 1e-9)

        find(By.res("tab_森林")).click()
        val month = waitFor(By.textContains("月的森林")).text
        find(By.text("‹")).click()
        waitUntil { device.findObject(By.textContains("月的森林"))?.text.let { it != null && it != month } }
        find(By.text("›")).click()
        waitUntil { device.findObject(By.textContains("月的森林"))?.text == month }

        reveal(By.res("day_$today"))
        doubleTap(By.res("day_$today"))
        waitFor(By.text("開心"))
        reveal(By.text("看看那天的隻字片語 ﹀")).click()
        reveal(By.text("今天把書架整理好了"))
        reveal(By.text("收起那天的隻字片語 ︿"), Direction.UP).click()
        assertGone(By.text("今天把書架整理好了"))
        reveal(By.text("← 回森林"), Direction.UP).click()
        waitFor(By.textContains("月的森林"))
        pause()
        assertFalse("那一天疊了兩層", device.hasObject(By.text("← 回森林")))

        // 三天前的那天過了補種的窗口：話還看得到，不再給按鈕
        repeat(ChronoUnit.MONTHS.between(YearMonth.from(missed), YearMonth.from(today)).toInt()) {
            find(By.text("‹")).click()
            pause()
        }
        reveal(By.res("day_$missed")).click()
        waitFor(By.text("這一天的樹沒有種下。那些話還留在這裡。"))
        find(By.text("那天忘了按種樹"))
        assertFalse(device.hasObject(By.text("種下這一天的樹")))
        pause()
        screenshot("tap-07-missed-day")
        find(By.text("← 回森林")).click()

        find(By.res("tab_週報")).click()
        waitFor(By.text("睡了一次好覺"))
        reveal(By.text("回森林看看 →")).click()
        waitFor(By.textContains("月的森林"))
        assertEquals("整理過的週報不重做", 1, claude.requests.size)
    }

    /** 打開 App 時日記本已經壞了：不閃退、說得出來、說一次就好，馬上能繼續寫，壞掉的那份留著。 */
    @Test
    fun brokenDiary() {
        val said = "壞掉之前說的話"
        Diary(AndroidSql(context), container.photosDir, { _, _, _, _ -> error("不呼叫 AI") }, PhotoPrep::prepare).send(said)
        val file = context.getDatabasePath(AndroidSql.NAME)
        RandomAccessFile(file, "rw").use { it.write(ByteArray(16)) }

        openFromLauncher(fresh = true)
        waitFor(By.text(Diary.DAMAGED), timeout = 30_000)
        pause()
        screenshot("tap-08-broken-diary")
        send("壞掉之後說的話")
        hideKeyboard()
        reveal(By.text("知道了"), Direction.UP).click()
        assertGone(By.text(Diary.DAMAGED))
        openFromLauncher(fresh = true)
        waitFor(By.text("壞掉之後說的話"))
        assertFalse("說過一次就好", device.hasObject(By.text(Diary.DAMAGED)))
        assertEquals(listOf("壞掉之後說的話"), messages())
        val kept = file.parentFile!!.listFiles { f -> f.name.startsWith("${file.name}.damaged-") && !f.name.endsWith("-journal") }!!.single()
        assertTrue("壞掉的那份要救得回來", kept.readBytes().decodeToString().contains(said))
    }

    /** 斷網：照樣能寫；給 key、種樹、看週報都說得出是網路的關係，話都還在。網路回來，再按一次就好。 */
    @Test
    fun offline() {
        val lastWeek = today.minusDays(today.dayOfWeek.value + 6L)
        container.diary.import(
            """{"days": [{"date": "$lastWeek", "status": "planted", "diary": "第一次自己換燈泡。", "emotion": "happy",
                "tree_reply": "亮起來了。", "planted_at": "${lastWeek}T22:00:00+08:00",
                "messages": [{"content": "自己換了燈泡", "created_at": "${lastWeek}T19:00:00+08:00"}]}]}""",
        )
        online(false)
        // 斷網要連真的 Claude 才試得出來：假的在手機裡面，沒有網路也連得到
        val fake = container.claudeBaseUrlForTests
        container.claudeBaseUrlForTests = null
        openFromLauncher(fresh = true)
        waitFor(By.res("composer_input"), timeout = 30_000)
        send("山上沒有訊號，也想說說話")
        hideKeyboard()
        reveal(By.text(PLANT), Direction.UP).click()
        waitFor(By.text("讓樹連上森林"))
        find(By.res("api_key_input")).text = "sk-ant-every-button-4444"
        hideKeyboard()
        reveal(By.text("連上森林")).click()
        waitFor(By.text(KeyCheck.Unreachable.message), timeout = 40_000)
        screenshot("tap-09-offline-key")
        assertNull("沒敲開門的 key 不能存", container.keyStore.get())
        reveal(By.text("先不用了，回去繼續寫")).click()

        container.keyStore.save("sk-ant-every-button-4444")
        reveal(By.text(PLANT), Direction.UP).click()
        waitFor(By.text(Diary.UNREACHABLE), timeout = 40_000)
        screenshot("tap-10-offline-plant")
        assertEquals(listOf("山上沒有訊號，也想說說話"), messages())
        assertEquals(DayStatus.COLLECTING, container.diary.today().day.status)
        find(By.res("tab_週報")).click()
        waitFor(By.text("再試一次"), timeout = 40_000)
        assertTrue(device.hasObject(By.text(Diary.UNREACHABLE)))

        online(true)
        container.claudeBaseUrlForTests = fake
        claude.reply("""{"good_things": ["自己換了燈泡"], "bad_things": [], "keywords": ["燈泡"], "advice": "亮著就好。"}""")
        find(By.text("再試一次")).click()
        waitFor(By.text("自己換了燈泡"), timeout = 20_000)
        find(By.res("tab_首頁")).click()
        claude.reply(HAPPY)
        reveal(By.text(PLANT), Direction.UP).click()
        closeReply()
        assertEquals(Emotion.HAPPY, container.diary.day(today)?.emotion)
    }

    private fun shell(command: String): String = device.executeShellCommand(command)

    /** 關掉或打開手機的網路，等系統真的切過去。 */
    private fun online(on: Boolean) {
        fun connected() = !shell("dumpsys connectivity").contains("Active default network: none")
        if (connected() == on) return
        val word = if (on) "enable" else "disable"
        shell("svc wifi $word")
        shell("svc data $word")
        waitUntil(timeout = 60_000) { connected() == on }
        pause(2000)
    }

    private fun giveKey(key: String) {
        find(By.res("api_key_input")).text = key
        hideKeyboard()
        reveal(By.text("連上森林")).click()
    }

    /** 等樹種好、把話說完，關掉它的回話。說完之前按鈕按不下去，所以一直按到收起來為止。 */
    private fun closeReply() {
        waitFor(By.text(DONE), timeout = 60_000)
        waitUntil(timeout = 40_000) {
            val button = device.findObject(By.text(DONE))
            runCatching { button?.click() }
            pause(500)
            button == null
        }
    }

    private fun assertGone(selector: BySelector) = waitUntil { !device.hasObject(selector) }

    private fun draftPhotos() = File(context.filesDir, "draft").list().orEmpty().toList()

    private companion object {
        const val PLANT = "種下今天的樹 🌱"
        const val DONE = "這棵樹種好了，今天先到這裡 🌙"
        const val HAPPY = """{"diary": "今天過得很踏實。", "emotion": "happy", "tree_reply": "我聽見了。", "memory": [], "keywords": []}"""
    }
}
