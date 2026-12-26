package com.twtrubiks.treesay

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.regex.Pattern

/**
 * 用 UiAutomator 操作整個 App 的測試共用的東西（[DemoRecordingTest]、[SystemUiTest]、[DailyLifeTest]、[EveryButtonTest]、[OvernightTest]）。
 *
 * 樹一直在風裡動，主執行緒每一格都排著畫面更新，永遠閒不下來：不用 ActivityScenario（會等主執行緒閒下來），
 * UiAutomator 也不等畫面「靜止」，找元件靠 [waitFor] 自己每 0.1 秒看一次。
 */
abstract class UiTest {
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val device: UiDevice = UiDevice.getInstance(instrumentation)
    protected val context = instrumentation.targetContext
    protected val container = context.container

    private val photoName = "treesay-picker.jpg"

    // record.sh 會把這個資料夾 pull 回來，放進 media branch 的 screenshots/
    protected val screenshotDir = File(context.getExternalFilesDir(null), "screenshots")

    /** 沒過的時候，留一張當下的畫面。 */
    @get:Rule
    val lastSight = object : TestWatcher() {
        override fun failed(e: Throwable, description: Description) = screenshot("failed-${description.methodName}")
    }

    @Before
    fun prepareUi() {
        // UiAutomator 每找一次元件都先等畫面「靜止」，預設最多等 10 秒。永遠等不到，每一步都白等
        Configurator.getInstance().waitForIdleTimeout = 0
        screenshotDir.mkdirs()
    }

    /** 直接開 App，畫面交給 UiAutomator 等（不用 ActivityScenario，見上面）。 */
    protected fun launchApp() {
        dismissAnrDialog()
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
    }

    protected fun find(selector: BySelector): UiObject2 = waitFor(selector)

    // device.wait(Until...) 一秒才看一次，每一步都多等快一秒；自己每 0.1 秒看一次
    protected fun waitFor(selector: BySelector, timeout: Long = 10_000): UiObject2 {
        poll(timeout) { device.findObject(selector) }?.let { return it }
        // 找不到時可能被系統 ANR 對話框擋住，關掉再找一次
        dismissAnrDialog()
        return requireNotNull(poll(timeout) { device.findObject(selector) }) { "畫面上找不到 $selector" }
    }

    protected fun <T : Any> poll(timeout: Long, block: () -> T?): T? {
        val end = SystemClock.uptimeMillis() + timeout
        while (true) {
            block()?.let { return it }
            if (SystemClock.uptimeMillis() > end) return null
            SystemClock.sleep(100)
        }
    }

    /** 往 [direction] 捲，直到 [selector] 整個出現在畫面上。 */
    protected fun reveal(selector: BySelector, direction: Direction = Direction.DOWN): UiObject2 {
        fun visible() = device.findObject(selector)?.takeIf { it.visibleBounds.height() > 0 }
        repeat(20) {
            // 換頁的那一瞬間兩個都找不到；換好之後內容少的頁面不能捲，所以等的時候兩個一起找
            var scrollable: UiObject2? = null
            poll(10_000) { visible() ?: device.findObject(By.scrollable(true))?.also { scrollable = it } }
            visible()?.let { return it }
            runCatching { scrollable?.scroll(direction, 0.5f) }
            SystemClock.sleep(300)
        }
        return find(selector)
    }

    /** 等它停下來再點：畫面還在捲的時候點下去，只會讓捲動停住，不算按到（人會等它停了才按）。 */
    protected fun clickWhenStill(selector: BySelector) {
        var before = find(selector).visibleBounds
        waitUntil {
            pause(300)
            val now = find(selector).visibleBounds
            (now == before).also { before = now }
        }
        find(selector).click()
    }

    protected fun waitUntil(timeout: Long = 10_000, condition: () -> Boolean) {
        checkNotNull(poll(timeout) { if (condition()) Unit else null }) { "等不到畫面變化" }
    }

    /** 鍵盤開著才按返回鍵收起來；沒開的時候按返回鍵會離開這一頁。 */
    protected fun hideKeyboard() {
        if (device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")) {
            device.pressBack()
            // 模擬器慢，鍵盤可能要兩秒才真的收完；收完畫面才往下移，太早量位置會點到別的東西
            val screen = instrumentation.uiAutomation
            poll(5000) { if (screen.windows.none { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }) Unit else null }
            SystemClock.sleep(500)
        }
    }

    protected fun waitGone(selector: BySelector) {
        poll(10_000) { if (device.findObject(selector) == null) Unit else null }
    }

    // 系統程式 ANR 時按「Close app」讓它重開；按 Wait 的話 5 秒後會再跳出來
    protected fun dismissAnrDialog() {
        device.findObject(By.res("android", "aerr_close"))?.click()
    }

    protected fun screenshot(name: String) {
        device.takeScreenshot(File(screenshotDir, "$name.png"), 0.5f, 90)
    }

    // 只是讓影片看得清楚的停頓；畫面一直在動，不等 idle
    protected fun pause(ms: Long = 800) {
        SystemClock.sleep(ms)
    }

    /** 手快，同一個地方連點兩下。 */
    protected fun doubleTap(selector: BySelector) {
        val at = find(selector).visibleCenter
        device.click(at.x, at.y)
        device.click(at.x, at.y)
    }

    /** 橫過來或轉回去，等轉場跑完：模擬器慢，還在轉的時候點下去會點在別的地方。 */
    protected fun rotate(sideways: Boolean) {
        if (sideways) device.setOrientationLeft() else device.setOrientationNatural()
        pause(3000)
    }

    /** 從桌面點圖示打開。[fresh]：App 沒開著，重新開一個；不然就回到剛剛那個畫面。 */
    protected fun openFromLauncher(fresh: Boolean = false) {
        dismissAnrDialog()
        val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
        if (fresh) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        pause(1500)
    }

    protected fun messages(): List<String> = container.diary.today().day.messages.map { it.content }

    /** 填字，看到真的填進去了才算數：鍵盤滑上來的那一下輸入框會被擋住一瞬間，那時填的字會不見。 */
    protected fun fill(selector: BySelector, text: String) = waitUntil {
        find(selector).text = text
        pause(200)
        runCatching { device.findObject(selector)?.text }.getOrNull() == text
    }

    protected fun type(text: String) {
        fill(By.res("composer_input"), text)
        pause(700)
    }

    protected fun send(text: String) {
        type(text)
        find(By.text("丟給樹")).click()
        // 送出成功會清空輸入框；清空之前就打下一句的話，會被這一下蓋掉
        waitUntil { device.findObject(By.res("composer_input"))?.text.isNullOrEmpty() }
        pause(900)
    }

    /** 跟某一句話同一列的那顆小按鈕（✎ 或 ✕）。 */
    protected fun beside(button: String, message: String): UiObject2 {
        repeat(5) {
            val anchor = reveal(By.text(message)).visibleCenter.y
            val nearest = device.findObjects(By.text(button)).minBy { kotlin.math.abs(it.visibleCenter.y - anchor) }
            // 量的時候畫面還在動，會拿到別句的按鈕：前後量到同一個位置才算數
            if (device.findObject(By.text(message))?.visibleCenter?.y == anchor) return nearest
            pause(300)
        }
        error("畫面一直在動，找不到「$message」旁邊的 $button")
    }

    /** 放進相簿的那張照片，每次畫出來都一樣：行程重開之後還能拿來對。 */
    protected fun galleryPhoto(): ByteArray {
        val bitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.rgb(140, 178, 217))
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    /** 放一張照片進相簿。Android 10 以後 App 可以直接寫進 MediaStore；Android 9 要權限，交給 shell 複製再掃描。 */
    protected fun putPhotoInGallery(): ByteArray {
        val bytes = galleryPhoto()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, photoName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/TreeSay")
            }
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            resolver.openOutputStream(uri)!!.use { it.write(bytes) }
        } else {
            val staged = File(context.getExternalFilesDir(null), photoName).apply { writeBytes(bytes) }
            device.executeShellCommand("cp ${staged.absolutePath} /sdcard/Pictures/$photoName")
            device.executeShellCommand(
                "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/$photoName",
            )
            staged.delete()
            SystemClock.sleep(2000)
        }
        return bytes
    }

    /**
     * 系統的挑選器：Android 11 以後是照片挑選器（格子、只有縮圖），Android 9、10 是檔案畫面（看得到檔名）。
     * 剛放進去的那張是最新的，排在第一個。
     */
    protected fun pickPhoto(shot: String) {
        val choices: List<BySelector> = listOf(
            By.text(photoName),
            By.res(Pattern.compile(".*:id/icon_thumbnail")),
            By.descStartsWith("Photo taken"),
        )
        fun look(timeout: Long) = poll(timeout) { choices.firstNotNullOfOrNull { device.findObject(it) } }
        // 檔案畫面會停在上次開的資料夾（例如剛匯出過的 Downloads），那裡沒有照片：跟真人一樣從側邊選單切到「最近」
        val picked = look(5000) ?: run {
            device.findObject(By.desc("Show roots"))?.click()
            poll(30_000) {
                // 選單還在滑出來的時候點下去會點空，沒換過去就再點一次
                look(0) ?: run {
                    device.findObject(By.text("Recent"))?.let { runCatching { it.click() } }
                    pause(1500)
                    null
                }
            }
        }
        pause(1000)
        screenshot(shot)
        requireNotNull(picked) { "挑選器裡找不到剛放進相簿的照片" }.click()
    }
}
