package com.twtrubiks.treesay

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * 放過一夜、跨過凌晨 4:00、App 整個被砍掉再打開。時鐘是真的調的（模擬器有 root），不是在程式裡假裝。
 *
 * 每一段是一次 `am instrument`（順序見 `record.sh`），段與段之間 App 的行程被砍掉、資料留著。
 * 時鐘只往後走，每一段從上一段停下來的那天接著過；跑完由 `record.sh` 調回來。
 */
@RunWith(AndroidJUnit4::class)
class OvernightTest : UiTest() {
    @get:Rule
    val claude = ScriptedClaude(container)

    @Before
    fun quietClock() {
        device.executeShellCommand("settings put global auto_time 0")
        container.motion.save(MotionPref.ON)
        wake()
    }

    /** 睡前：說了一句、改到一半、挑了照片、下一句打好沒送出，「先不想」也按過了。然後 App 被砍掉。 */
    @Test
    fun part1Night() {
        putPhotoInGallery()
        setClock(LocalDate.now().plusDays(1).atTime(23, 40))
        openFromLauncher(fresh = true)
        waitFor(By.text("先不想"), timeout = 30_000).click()
        waitGone(By.text("先不想"))
        send("今天把登入修好了")
        hideKeyboard()
        beside("✎", "今天把登入修好了").click()
        fill(By.res("edit_input"), "今天把登入修好了，好累")
        hideKeyboard()
        reveal(By.res("photo_button")).click()
        pickPhoto("night-01-picker")
        waitUntil(timeout = 20_000) { container.draft.photo != null }
        reveal(By.res("composer_input"))
        fill(By.res("composer_input"), "明天記得買牛奶")
        pause()
        hideKeyboard()
        pause(1000)
        screenshot("night-02-before-kill")
        assertEquals(listOf("今天把登入修好了"), messages())
    }

    /** 重新打開，什麼都沒掉。關掉螢幕睡一覺，早上打開：換了新的一天、新的一題，沒送出的還在，照片真的送得出去。 */
    @Test
    fun part2Morning() {
        val lastNight = LocalDate.now()
        setClock(lastNight.atTime(23, 55))
        openFromLauncher(fresh = true)
        waitFor(By.res("composer_input"), timeout = 30_000)
        assertEquals("今天把登入修好了，好累", reveal(By.res("edit_input")).text)
        assertUnsentKept("App 被砍掉再打開")
        assertFalse("說過先不想的問題又冒出來", device.hasObject(By.text("先不想")))
        pause(1000)
        screenshot("night-03-after-kill")

        sleep()
        setClock(lastNight.plusDays(1).atTime(8, 10))
        wake()
        waitFor(By.textContains("昨天說的話還放著"), timeout = 20_000)
        assertUnsentKept("放了一夜再打開")
        assertTrue("新的一天要有新的一題", device.hasObject(By.text("先不想")))
        assertFalse("昨天那則已經不能改了", device.hasObject(By.res("edit_input")))
        assertEquals(emptyList<String>(), messages())
        screenshot("night-04-next-morning")

        reveal(By.text("丟給樹")).click()
        waitUntil { messages().isNotEmpty() }
        pause(1500)
        val sent = container.diary.today().day
        assertEquals(lastNight.plusDays(1), sent.date)
        assertEquals("明天記得買牛奶", sent.messages.single().content)
        val saved = requireNotNull(container.diary.photoFile(requireNotNull(sent.messages.single().photo) { "照片沒有跟著送出" }))
        assertArrayEquals("存下來的是挑的那張原圖", galleryPhoto(), saved.readBytes())
        assertEquals("送出後不留第二份", null, container.draft.photo)
        assertTrue(find(By.res("composer_input")).text.isNullOrEmpty())
        screenshot("night-05-sent")
    }

    /** 03:58 按下種樹，樹還在長就過了 4:00：樹種在按下去的那天，帶人去看它。 */
    @Test
    fun part3PlantAcrossFour() {
        val planted = LocalDate.now()
        val night = planted.plusDays(1)
        setClock(night.atTime(3, 58))
        container.keyStore.save("sk-ant-overnight-1234")
        openFromLauncher(fresh = true)
        waitFor(By.res("composer_input"), timeout = 30_000)
        reveal(By.text("明天記得買牛奶"))
        claude.reply(HAPPY, delaySeconds = 8)
        reveal(By.text(PLANT), Direction.UP).click()
        waitUntil(timeout = 20_000) { claude.requests.isNotEmpty() }
        setClock(night.atTime(4, 1))
        waitFor(By.text("開心"), timeout = 30_000)
        waitFor(By.text("← 回首頁"))
        pause(1500)
        screenshot("night-06-planted-across-four")
        assertPlanted(planted, Emotion.HAPPY)
        assertTrue("照片要給樹看", claude.requests.single()["messages"][0]["content"].any { it["type"].asText() == "image" })

        find(By.text("← 回首頁")).click()
        assertNewDay(night)
        screenshot("night-07-home-after-four")
    }

    /** 03:58 話打好了沒送出，按種樹才發現沒有 key，拿到 key 時過了 4:00：接著種的還是按下去的那天，那句話也在裡面。 */
    @Test
    fun part4KeyAcrossFour() {
        val planted = LocalDate.now()
        val night = planted.plusDays(1)
        setClock(night.atTime(3, 58))
        container.keyStore.clear()
        openFromLauncher(fresh = true)
        waitFor(By.res("composer_input"), timeout = 30_000)
        type("半夜睡不著，跟自己生悶氣")
        hideKeyboard()
        reveal(By.text(PLANT), Direction.UP).click()
        waitFor(By.text("讓樹連上森林"))
        setClock(night.atTime(4, 1))
        claude.reply(SAD)
        find(By.res("api_key_input")).text = "sk-ant-overnight-5678"
        hideKeyboard()
        reveal(By.text("連上森林")).click()
        waitFor(By.text("難過"), timeout = 30_000)
        pause(1500)
        screenshot("night-08-key-across-four")
        assertPlanted(planted, Emotion.SAD)
        assertEquals(listOf("半夜睡不著，跟自己生悶氣"), container.diary.day(planted)?.messages?.map { it.content })
        assertEquals(1, claude.requests.size)
        // 首頁回得去，不會又被帶走
        find(By.text("← 回首頁")).click()
        assertNewDay(night)
        pause(1500)
        assertNewDay(night)
    }

    /** 樹的回話開著就睡著了，隔天早上回來：話還在，看完關掉，首頁是新的一天。 */
    @Test
    fun part5ReplyLeftOpen() {
        val planted = LocalDate.now()
        setClock(planted.atTime(22, 0))
        container.keyStore.save("sk-ant-overnight-1234")
        openFromLauncher(fresh = true)
        waitFor(By.res("composer_input"), timeout = 30_000)
        // 說得很長：等待畫面只露前幾行，樹和收工的按鈕要一直在畫面上（下面找 DONE 時都沒有捲動）
        send("把拖很久的信回完了，".repeat(30))
        hideKeyboard()
        claude.reply(HAPPY)
        reveal(By.text(PLANT), Direction.UP).click()
        waitFor(By.text(DONE), timeout = 60_000)
        sleep()
        setClock(planted.plusDays(1).atTime(8, 0))
        wake()
        waitFor(By.text(DONE))
        pause(1000)
        screenshot("night-09-reply-next-morning")
        poll(40_000) {
            device.findObject(By.text(DONE))?.let { runCatching { it.click() } }
            pause(500)
            device.findObject(By.res("composer_input"))
        }
        assertPlanted(planted, Emotion.HAPPY)
        assertNewDay(planted.plusDays(1))
    }

    /** 額度用完、帳號用不了這個模型：說得出該去修什麼，話都還在，修好了再按一次就種得下去。 */
    @Test
    fun part6NothingLeftToPay() {
        val day = LocalDate.now()
        setClock(day.atTime(21, 0))
        container.keyStore.save("sk-ant-overnight-1234")
        openFromLauncher(fresh = true)
        waitFor(By.res("composer_input"), timeout = 30_000)
        send("今天平平淡淡")
        hideKeyboard()

        claude.fail(400, "invalid_request_error", "Your credit balance is too low to access the Anthropic API.")
        reveal(By.text(PLANT), Direction.UP).click()
        waitFor(By.text(Diary.OUT_OF_CREDIT), timeout = 20_000)
        pause()
        screenshot("night-10-out-of-credit")
        claude.fail(400, "invalid_request_error", "In order to access this model, your organization or workspace must have data retention enabled.")
        reveal(By.text(PLANT), Direction.UP).click()
        waitFor(By.text(Diary.MODEL_UNAVAILABLE), timeout = 20_000)
        pause()
        screenshot("night-11-model-unavailable")
        assertEquals("沒有白白重試", 2, claude.requests.size)
        assertEquals(listOf("今天平平淡淡"), messages())

        claude.reply(HAPPY)
        reveal(By.text(PLANT), Direction.UP).click()
        waitFor(By.text(DONE), timeout = 60_000)
        assertPlanted(day, Emotion.HAPPY)
    }

    private fun assertUnsentKept(moment: String) {
        assertEquals("$moment，打到一半的字", "明天記得買牛奶", reveal(By.res("composer_input")).text)
        val photo = requireNotNull(container.draft.photo) { "$moment，挑好的照片不見了" }
        assertArrayEquals("$moment，挑好的照片", galleryPhoto(), container.draft.photoFile(photo).readBytes())
    }

    private fun assertPlanted(date: LocalDate, emotion: Emotion) {
        val day = requireNotNull(container.diary.day(date))
        assertEquals(DayStatus.PLANTED, day.status)
        assertEquals(emotion, day.emotion)
    }

    /** 首頁是 [date] 這個新的一天：還沒說過話，可以寫。 */
    private fun assertNewDay(date: LocalDate) {
        waitFor(By.res("composer_input"))
        waitFor(By.text("先不想"))
        val today = container.diary.today().day
        assertEquals(date, today.date)
        assertEquals(DayStatus.COLLECTING, today.status)
        assertEquals(emptyList<String>(), messages())
    }

    /** 喚醒螢幕、滑開鎖定畫面。 */
    /**
     * 關螢幕，等到 App 真的停下來才算睡著。關螢幕有一段淡出，慢的時候不只一秒半；
     * 還沒關完就按開，App 從頭到尾都醒著，測不到「放了一夜再打開」。
     */
    private fun sleep() {
        device.sleep()
        waitUntil {
            var awake = true
            instrumentation.runOnMainSync {
                awake = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).isNotEmpty()
            }
            !awake
        }
    }

    private fun wake() {
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        pause(1500)
    }

    /** 把模擬器的時鐘調到本地時間 [at]。 */
    private fun setClock(at: LocalDateTime) {
        val utc = at.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC)
        val said = device.executeShellCommand("su 0 date -u ${utc.format(DateTimeFormatter.ofPattern("MMddHHmmyyyy.ss"))}")
        val off = Duration.between(at, LocalDateTime.now()).abs()
        check(off < Duration.ofSeconds(20)) { "時鐘調不動，差了 $off：$said" }
    }

    private companion object {
        const val PLANT = "種下今天的樹 🌱"
        const val DONE = "這棵樹種好了，今天先到這裡 🌙"
        const val HAPPY = """{"diary": "把事情做完了，心裡鬆了一口氣。", "emotion": "happy", "tree_reply": "我聽見了，也替你收好了。", "memory": [], "keywords": ["鬆了一口氣"]}"""
        const val SAD = """{"diary": "半夜睡不著，跟自己生悶氣。", "emotion": "sad", "tree_reply": "睡不著的夜裡，我陪著你。", "memory": [], "keywords": ["睡不著"]}"""
    }
}
