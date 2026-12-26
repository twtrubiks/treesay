package com.twtrubiks.treesay

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.regex.Pattern

/**
 * 系統的畫面：照片挑選器、存檔與開檔的檔案畫面、系統的「移除動畫」。這些不是 App 畫的，
 * 每個 Android 版本長得不一樣（Android 9 是檔案畫面，Android 11 以後是照片挑選器），只能在模擬器上點一次才知道接不接得上。
 * 不錄影（`record.sh` 在錄影之後、先清掉 App 資料再跑），截圖存成 `system-*.png`。
 */
@RunWith(AndroidJUnit4::class)
class SystemUiTest : UiTest() {
    /** 改過 `wm size` 之後，UiAutomator 的截圖只拍得到左上角一塊、還放大了；`screencap` 拍的是整塊螢幕。 */
    private fun screenshotWhole(name: String) {
        device.executeShellCommand("screencap -p ${File(screenshotDir, "$name.png").path}")
    }

    @After
    fun restore() {
        device.executeShellCommand("settings put global animator_duration_scale 1")
        device.executeShellCommand("wm size reset")
        device.executeShellCommand("wm density reset")
        device.executeShellCommand("settings put system font_scale 1.0")
        device.setOrientationNatural()
        device.unfreezeRotation()
        container.motion.save(MotionPref.ON)
        container.claudeBaseUrlForTests = null
    }

    /** 跟網頁版一樣，畫面要不要動由 App 自己的開關決定：系統移除動畫時，選「開」樹照樣在動，選「關」才安靜。 */
    @Test
    fun appMotionSwitchWinsOverSystemRemoveAnimations() {
        device.executeShellCommand("settings put global animator_duration_scale 0")
        container.motion.save(MotionPref.ON)
        launchApp()
        waitFor(By.res("composer_input"), timeout = 30_000)
        pause(2000)
        screenshot("system-01-motion-on")
        assertTrue("系統移除動畫、App 選「開」：樹要在動", moving())

        container.motion.save(MotionPref.OFF)
        launchApp()
        waitFor(By.res("composer_input"), timeout = 30_000)
        pause(2000)
        assertFalse("App 選「關」：畫面要安靜", moving())

        container.motion.save(MotionPref.SYSTEM)
        launchApp()
        waitFor(By.res("composer_input"), timeout = 30_000)
        pause(2000)
        assertFalse("App 選「跟系統」、系統移除動畫：畫面要安靜", moving())
    }

    /** 小手機（360×640dp）、系統字體調到最大、開著鍵盤、橫著拿：寫得很長，也看得到自己在寫什麼、按得到「丟給樹」。 */
    @Test
    fun smallPhoneWithLargeText() {
        container.motion.save(MotionPref.OFF)
        container.keyStore.clear()
        val photo = File(context.cacheDir, "small-phone.jpg").apply { writeBytes(galleryPhoto()) }
        runBlocking { container.draft.takePhoto(Uri.fromFile(photo)) }
        device.executeShellCommand("wm size 720x1280")
        device.executeShellCommand("wm density 320")
        device.executeShellCommand("settings put system font_scale 1.3")
        pause(4000)
        launchApp()
        waitFor(By.res("composer_input"), timeout = 30_000)
        pause(1500)
        screenshotWhole("system-08-small-home")

        // 最擠的時候：題目、照片、寫了十幾行、鍵盤都在
        reveal(By.text("聊聊這個")).click()
        pause(1500)
        val long = "今天發生了好多事，想一件一件慢慢說給你聽。".repeat(12)
        type(long)
        screenshotWhole("system-09-small-typing")
        assertRoomToWrite("直著拿", atLeast = 70) // 放大的字兩行
        find(By.text("丟給樹")).click()
        waitUntil { messages().lastOrNull() == long }

        rotate(sideways = true)
        find(By.res("composer_input")).click()
        pause(1500)
        type("橫著拿也寫得下去")
        screenshotWhole("system-10-small-landscape")
        assertRoomToWrite("橫著拿", atLeast = 49) // 只剩窄窄一條，看得到正在寫的那一行
        find(By.text("丟給樹")).click()
        waitUntil { messages().lastOrNull() == "橫著拿也寫得下去" }

        // 橫著拿、鍵盤開著改一句說過的話：下面的輸入框讓開，不用捲就看得到正在改的字和「改好」
        hideKeyboard()
        beside("✎", "橫著拿也寫得下去").click()
        waitUntil { !device.hasObject(By.text("丟給樹")) }
        pause(1500)
        screenshotWhole("system-13-small-landscape-edit")
        fill(By.res("edit_input"), "橫著拿也改得動")
        find(By.text("改好")).click()
        waitUntil { messages().lastOrNull() == "橫著拿也改得動" }
        find(By.text("丟給樹"))
        rotate(sideways = false)

        hideKeyboard()
        reveal(By.text("種下今天的樹 🌱"), Direction.UP).click()
        waitFor(By.text("讓樹連上森林"))
        find(By.res("api_key_input")).click()
        pause(1500)
        screenshotWhole("system-11-small-key")
        // 按鍵盤上的「完成」送出、沒連上：原因要自己出現在鍵盤上面，不用捲去找
        container.claudeBaseUrlForTests = "http://127.0.0.1:1"
        find(By.res("api_key_input")).text = "sk-ant-small-phone-0000"
        device.pressEnter()
        find(By.textContains("連不上森林"))
        pause()
        screenshotWhole("system-14-small-key-offline")
        reveal(By.text("連上森林"))
        hideKeyboard()
        reveal(By.text("先不用了，回去繼續寫")).click()
        reveal(By.text("設定"), Direction.UP).click()
        reveal(By.text("匯出日記"))
        screenshotWhole("system-12-small-settings")
    }

    /**
     * 輸入框真的看得到字，「丟給樹」整顆都在鍵盤上面。
     * 能點的東西再扁，系統也回報至少 48dp（可以點的範圍）：要比 48 大，量到的才是看得到的高度。
     */
    private fun assertRoomToWrite(how: String, atLeast: Int) {
        val dp = 2 // 密度 320
        val input = find(By.res("composer_input")).visibleBounds
        val button = find(By.text("丟給樹")).visibleBounds
        assertTrue("$how：輸入框只剩 ${input.height() / dp}dp", input.height() >= atLeast * dp)
        assertTrue("$how：「丟給樹」只剩 ${button.height() / dp}dp", button.height() >= 24 * dp)
    }

    /** 隔一下拍兩張，App 的畫面（不含狀態列）有沒有變。 */
    private fun moving(): Boolean {
        val first = instrumentation.uiAutomation.takeScreenshot()
        SystemClock.sleep(700)
        val second = instrumentation.uiAutomation.takeScreenshot()
        val top = first.height / 10
        fun app(b: Bitmap) = Bitmap.createBitmap(b, 0, top, b.width, b.height - top * 2)
        return !app(first).sameAs(app(second))
    }

    /**
     * 從系統的照片挑選器挑一張照片丟給樹、從「設定」匯出到 Download、再從系統的檔案畫面把那份檔案匯回來。
     * 匯回來的是手機上已經有的日子，只加不蓋，所以會說「留著原樣」。
     */
    @Test
    fun photoPickerAndBackupFilesScreens() {
        container.motion.save(MotionPref.ON)
        val photo = putPhotoInGallery()
        launchApp()
        find(By.res("photo_button")).click()
        pickPhoto("system-02-picker")
        // 選好之後回到首頁，輸入框上方有預覽和拿掉的 ✕
        waitFor(By.text("✕"), timeout = 20_000)
        pause(1500)
        screenshot("system-03-photo-picked")
        fill(By.res("composer_input"), "從相簿挑的天空")
        hideKeyboard()
        find(By.text("丟給樹")).click()
        waitFor(By.text("從相簿挑的天空"))
        val sent = container.diary.today().day.messages.last()
        val saved = requireNotNull(container.diary.photoFile(requireNotNull(sent.photo) { "照片沒有跟著送出" }))
        assertTrue("存下來的是挑的那張原圖", saved.readBytes().contentEquals(photo))
        pause(1500)
        screenshot("system-04-photo-sent")

        // 匯出：系統的存檔畫面，存到 Download
        // 送出後捲到了最下面，「設定」在最上面
        reveal(By.text("設定"), Direction.UP).click()
        reveal(By.text("匯出日記")).click()
        val fileName = "treesay-${LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)}.json"
        openDownloads()
        pause(1000)
        screenshot("system-05-export-screen")
        find(By.text(Pattern.compile("(?i)save|儲存"))).click()
        waitFor(By.textContains("匯出好了"), timeout = 20_000)
        val exported = device.executeShellCommand("cat /sdcard/Download/$fileName")
        val day = ObjectMapper().readTree(exported)["days"].single()
        assertEquals("從相簿挑的天空", day["messages"].last()["content"].asText())
        assertEquals(sent.photo, day["messages"].last()["photo"].asText())
        pause(1000)

        // 匯入：系統的開檔畫面，挑剛剛那份
        reveal(By.text("匯入")).click()
        openDownloads()
        pause(1000)
        screenshot("system-06-import-screen")
        find(By.text(fileName)).click()
        waitFor(By.textContains("留著原樣"), timeout = 20_000)
        pause(1000)
        screenshot("system-07-imported")
    }

    /**
     * 檔案畫面切到 Download（左上角的選單）。存檔畫面一打開可能停在「最近」，那裡不能存。
     * 標題列上可能也寫著 Downloads（被選單蓋住，點不到），選單裡的那個在它下面；選單收起來之後下面的按鈕才點得到。
     */
    private fun openDownloads() {
        val roots = poll(15_000) { device.findObject(By.desc("Show roots")) } ?: return
        roots.click()
        waitFor(By.text("Downloads"))
        pause(800)
        device.findObjects(By.text("Downloads")).maxBy { it.visibleCenter.y }.click()
        waitGone(By.text(Pattern.compile("Save to|Open from")))
        pause(500)
    }
}
