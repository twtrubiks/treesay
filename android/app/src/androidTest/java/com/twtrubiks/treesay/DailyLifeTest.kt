package com.twtrubiks.treesay

import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import com.fasterxml.jackson.databind.ObjectMapper
import org.hamcrest.CoreMatchers.equalTo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * 照一個真的人會有的樣子過一天，好事和壞事都有。[DemoRecordingTest] 走的是順利的路，這裡走的是手忙腳亂的那條：
 * 連點、空白也按送出、打到一半接電話、轉螢幕、切頁、改字、收回、沒送出就按種樹、種樹種不起來再按一次、等的時候切走。
 *
 * 白天、晚上、過幾天回頭看是三次 `am instrument`（見 `record.sh`），中間整個 App 的行程被關掉——白天丟的話晚上要還在。
 * 假伺服器回的兩篇日記是真的 Opus 5.6 拿同樣的訊息寫的，情緒也是它選的：
 * 份量差不多的好事和壞事，昨天先壞後好是「開心」，今天先好後壞是「難過」。
 *
 * 「字還在不在」用 [stillThere] 記下來、最後一起報：一處掉了字，後面的流程照樣走完。
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DailyLifeTest : UiTest() {
    @get:Rule
    val kept = ErrorCollector()

    @get:Rule
    val claude = ScriptedClaude(container)

    private val today: LocalDate = TreeDay.effectiveDate(LocalDateTime.now())
    private val yesterday: LocalDate = today.minusDays(1)

    @Before
    fun startTree() {
        container.keyStore.save("sk-ant-daily-life-5678")
        container.motion.save(MotionPref.ON)
    }

    @After
    fun cleanUp() {
        device.setOrientationNatural()
        device.unfreezeRotation()
    }

    /** 白天：剛從舊版更新上來、補種昨天、隨手丟兩句話。 */
    @Test
    fun daytime() {
        // 舊版存下的設定：只改過 effort，型號也一起被存成當時的 5.5
        context.getSharedPreferences("ai_settings", 0).edit(commit = true) {
            putString("plant_model", "claude-opus-5-5")
            putString("plant_effort", "low")
        }
        seedYesterday()
        openFromLauncher(fresh = true)

        // 昨天忘了種：先氣到、後來被同事慶生
        waitFor(By.textContains("昨天說的話還放著"), timeout = 30_000).click()
        waitFor(By.text("種下這一天的樹"))
        claude.reply(YESTERDAY)
        find(By.text("種下這一天的樹")).click()
        waitFor(By.text("開心"), timeout = 30_000)
        pause(1500)
        screenshot("life-01-yesterday-bad-then-good")
        assertEquals(Emotion.HAPPY, container.diary.day(yesterday)?.emotion)
        assertEquals("claude-opus-5-6", claude.requests.single()["model"].asText())
        assertEquals("使用者選過的 effort 要留著", "low", claude.requests.single()["output_config"]["effort"].asText())
        find(By.text("← 回首頁")).click()

        // 今天的問題先不想：切去別頁再回來，不會又問一次
        find(By.text("先不想")).click()
        waitGone(By.text("先不想"))
        find(By.res("tab_記憶")).click()
        waitFor(By.text("樹記得的事"))
        find(By.res("tab_首頁")).click()
        waitFor(By.res("composer_input"))
        pause()
        assertFalse("說過先不想的問題又冒出來", device.hasObject(By.text("先不想")))

        // 什麼都沒寫、只有空白和換行，按了送出：什麼事都不該發生
        type(" \n ")
        find(By.text("丟給樹")).click()
        pause()
        assertTrue(messages().isEmpty())

        // 有換行、有表情符號，手快連點兩下送出：只收下一則
        type("收到錄取通知了🎉\n好開心！！")
        doubleTap(By.text("丟給樹"))
        waitUntil { messages().isNotEmpty() }
        pause(1500)
        assertEquals(listOf("收到錄取通知了🎉\n好開心！！"), messages())

        // 打到一半電話來了：按 Home 出去、再回來，接著轉了一下螢幕，字都還在
        type("跟媽媽視訊報喜")
        device.pressHome()
        pause(1500)
        openFromLauncher()
        assertEquals("跟媽媽視訊報喜", waitFor(By.res("composer_input")).text)
        rotate(sideways = true)
        assertEquals("跟媽媽視訊報喜", reveal(By.res("composer_input")).text)
        rotate(sideways = false)
        type("跟媽媽視訊報喜，她比我還激動")
        find(By.text("丟給樹")).click()
        waitUntil { messages().size == 2 }
        pause(1000)
        screenshot("life-02-daytime")

        // 設定頁：更新之後停在 Opus 5.6，effort 還是自己選的 low
        hideKeyboard()
        reveal(By.text("設定"), Direction.UP).click()
        waitFor(By.text("Opus 5.6（預設）"))
        pause()
        screenshot("life-03-settings-after-update")
        assertEquals(AiProfile("claude-opus-5-6", "low"), container.settings.profile(Purpose.PLANT))
        assertEquals(AiProfile("claude-sonnet-5-6", "medium"), container.settings.profile(Purpose.WEEKLY))

        // 種到一半整個 App 被系統關掉：這個行程等一下就結束，那天停在「正在種」。晚上重新打開，要能照常寫、照常種
        AndroidSql(context).execute(
            "UPDATE days SET status = 'planting', planting_started_at = ? WHERE date = ?",
            OffsetDateTime.now().toString(), today.toString(),
        )
    }

    /** 晚上：App 被系統關掉過，重新打開。跟朋友吵了架，種下今天。 */
    @Test
    fun evening() {
        openFromLauncher(fresh = true)
        waitFor(By.res("composer_input"), timeout = 30_000)
        reveal(By.text("跟媽媽視訊報喜，她比我還激動"))
        assertEquals("白天說的話要還在", 2, messages().size)

        // 打錯字，改掉；手滑多送了一則，收回
        send("晚上跟最好的朋友大炒一架")
        send("嗯")
        hideKeyboard()
        // 一則改到一半，沒按「改好」就去改另一則：前一則照改到的樣子收好
        beside("✎", "嗯").click()
        fill(By.res("edit_input"), "嗯嗯")
        hideKeyboard()
        beside("✎", "晚上跟最好的朋友大炒一架").click()
        waitUntil { messages().last() == "嗯嗯" }
        waitUntil { device.findObject(By.res("edit_input"))?.text == "晚上跟最好的朋友大炒一架" }
        fill(By.res("edit_input"), "晚上跟最好的朋友大吵一架，很難過")
        hideKeyboard()
        // 改到一半轉了一下螢幕
        rotate(sideways = true)
        rotate(sideways = false)
        screenshot("life-04-editing-rotated")
        stillThere("改到一半轉螢幕", "晚上跟最好的朋友大吵一架，很難過", device.findObject(By.res("edit_input"))?.text)
        if (!device.hasObject(By.res("edit_input"))) {
            beside("✎", "晚上跟最好的朋友大炒一架").click()
            fill(By.res("edit_input"), "晚上跟最好的朋友大吵一架，很難過")
            hideKeyboard()
        }
        find(By.text("改好")).click()
        waitUntil { !device.hasObject(By.res("edit_input")) }
        waitFor(By.text("晚上跟最好的朋友大吵一架，很難過"))
        // 手滑按到別句的 ✕（還連點兩下）：問過才收，留得住
        val slip = beside("✕", "晚上跟最好的朋友大吵一架，很難過").visibleCenter
        device.click(slip.x, slip.y)
        device.click(slip.x, slip.y)
        waitFor(By.text("要收回這句嗎？"))
        pause()
        screenshot("life-05a-ask-before-retract")
        clickWhenStill(By.text("留著"))
        waitGone(By.text("要收回這句嗎？"))
        beside("✕", "嗯嗯").click()
        clickWhenStill(By.text("收回"))
        waitGone(By.text("嗯嗯"))
        val said = listOf("收到錄取通知了🎉\n好開心！！", "跟媽媽視訊報喜，她比我還激動", "晚上跟最好的朋友大吵一架，很難過")
        assertEquals(said, messages())
        pause()
        screenshot("life-05-evening")

        // 打到一半，切去森林看一眼再回來
        type("其實我也有不對")
        hideKeyboard()
        find(By.res("tab_森林")).click()
        waitFor(By.textContains("月的森林"))
        find(By.res("tab_首頁")).click()
        pause(1500)
        screenshot("life-06-draft-after-switching")
        stillThere("切去森林再回來", "其實我也有不對", find(By.res("composer_input")).text)

        // 按返回鍵離開，過一會兒再從桌面打開：Android 9 會把整個畫面關掉
        device.pressBack()
        waitGone(By.res("composer_input"))
        openFromLauncher()
        stillThere("按返回鍵離開再打開", "其實我也有不對", find(By.res("composer_input")).text)

        // 在森林裡點今天那一格：今天還沒種，回首頁接著說，不是去一個不能寫字的頁面
        find(By.res("tab_森林")).click()
        waitFor(By.textContains("月的森林"))
        reveal(By.res("day_$today")).click()
        waitFor(By.res("composer_input"))
        pause()
        stillThere("從森林點今天回來", "其實我也有不對", find(By.res("composer_input")).text)

        // 沒按送出就按了種樹：那句先收下。Claude 正忙，兩次都沒成；等的時候切去森林，回來要看得到原因，說過的話都在
        repeat(2) { claude.fail(529, "overloaded_error", "Overloaded", delaySeconds = 3) }
        claude.requests.clear()
        reveal(By.text("種下今天的樹 🌱"), Direction.UP).click()
        waitFor(By.text("樹正在慢慢長大……"))
        find(By.res("tab_森林")).click()
        waitFor(By.textContains("月的森林"))
        waitUntil(timeout = 30_000) { claude.requests.size == 2 && container.diary.today().day.status == DayStatus.COLLECTING }
        pause(1500)
        find(By.res("tab_首頁")).click()
        waitFor(By.text(Diary.TREE_ASLEEP))
        pause(1000)
        screenshot("life-07-tree-asleep")
        assertEquals(said + "其實我也有不對", messages())
        assertTrue(find(By.res("composer_input")).text.isNullOrEmpty())
        assertEquals(DayStatus.COLLECTING, container.diary.today().day.status)

        // 一則改到一半沒按「改好」、一句打好了沒送出，就按了種樹（心急，連點兩下），手一歪又轉了螢幕。
        // 這次先收到一份對不上格式的，重送才成；等的時候切出去滑手機
        beside("✎", "其實我也有不對").click()
        fill(By.res("edit_input"), "其實我也有不對，話說得太重了")
        hideKeyboard()
        type("明天想跟他道歉")
        hideKeyboard()
        claude.reply(TODAY.take(40), stopReason = "schema_enforcement_failed")
        claude.reply(TODAY, delaySeconds = 12)
        claude.requests.clear()
        reveal(By.text("種下今天的樹 🌱"), Direction.UP)
        doubleTap(By.text("種下今天的樹 🌱"))
        device.setOrientationLeft()
        pause(1000)
        device.setOrientationNatural()
        pause(1000)
        waitFor(By.text("樹正在慢慢長大……"))
        pause(1000)
        device.pressHome()
        waitUntil(timeout = 60_000) { container.diary.today().day.status == DayStatus.PLANTED }
        openFromLauncher()
        waitFor(By.text("難過"), timeout = 20_000)
        pause(1500)
        screenshot("life-08-today-good-then-bad")

        // 連點沒有多花一次錢：對不上格式的那次、重送成功的那次，就兩個請求
        assertEquals(2, claude.requests.size)
        for (body in claude.requests) {
            assertEquals("claude-opus-5-6", body["model"].asText())
            assertFalse(body.has("tools"))
        }
        // 改到一半的、沒送出的，都進了日記的素材，而且各只有一則
        val all = said + "其實我也有不對，話說得太重了" + "明天想跟他道歉"
        assertEquals(all, messages())
        val prompt = claude.requests.last()["messages"][0]["content"].last()["text"].asText()
        for (text in all) assertTrue("沒送出去：$text", prompt.contains("] $text"))
        assertFalse("收回的話不能送出去", prompt.contains("] 嗯"))

        // 心急的人會一直按：樹一個字一個字說完之前按不下去，說完那一下才收起來
        reveal(By.text("這棵樹種好了，今天先到這裡 🌙"))
        poll(40_000) {
            device.findObject(By.text("這棵樹種好了，今天先到這裡 🌙"))?.let { runCatching { it.click() } }
            pause(500)
            device.findObject(By.text("新的想法，留到明天的樹。明天見 🌙"))
        }
        waitFor(By.text("新的想法，留到明天的樹。明天見 🌙"))
        pause(1000)
        screenshot("life-09-after-planting")
        assertEquals(Emotion.SAD, container.diary.day(today)?.emotion)

        // 森林裡兩棵樹：昨天開心、今天難過；點進去，當天說過的好事壞事都看得到
        find(By.res("tab_森林")).click()
        waitFor(By.textContains("月的森林"))
        pause(1500)
        screenshot("life-10-forest")
        find(By.res("day_$today")).click()
        waitFor(By.text("難過"))
        reveal(By.text("看看那天的隻字片語 ﹀")).click()
        reveal(By.text("明天想跟他道歉"))
        pause()
        screenshot("life-11-day-detail")

        // 失敗的 529 沒有計費；補種、對不上格式的、成功的各記一筆，都算得出錢
        val month = container.diary.usage().months.first()
        assertEquals(0, month.unpricedCalls)
        assertEquals(3 * (2400 * 4 + 900 * 20) / 1e6, month.plantUsd, 1e-9)
    }

    /**
     * 過幾天回頭看：森林翻到以前的月份，點進某一天再回來，還停在那個月。
     * 週報挑了好幾週前的那一週，沒有 key，拿了 key 回來還是那一週；樹睡著了，按「再試一次」就整理得出來。
     */
    @Test
    fun lookingBack() {
        val old = today.minusDays(40)
        container.diary.import(
            """{"days": [{"date": "$old", "status": "planted", "diary": "第一次自己做晚餐，煮得有點焦。", "emotion": "calm",
                "tree_reply": "焦掉的那一鍋，我也聞到了。", "keywords": ["晚餐"], "planted_at": "${old}T22:00:00+08:00",
                "messages": [{"content": "第一次自己做晚餐", "created_at": "${old}T19:00:00+08:00"}]}]}""",
        )
        openFromLauncher(fresh = true)
        waitFor(By.res("tab_森林"), timeout = 30_000).click()
        repeat(ChronoUnit.MONTHS.between(YearMonth.from(old), YearMonth.from(today)).toInt()) {
            find(By.text("‹")).click()
            pause()
        }
        val month = find(By.textContains("月的森林")).text
        reveal(By.res("day_$old")).click()
        waitFor(By.text("第一次自己做晚餐，煮得有點焦。"))
        find(By.text("← 回森林")).click()
        assertEquals("回來要停在原本翻到的那個月", month, waitFor(By.textContains("月的森林")).text)
        waitFor(By.res("day_$old"))
        pause()
        screenshot("life-12-forest-stays")

        container.keyStore.clear()
        val week = old.minusDays((old.dayOfWeek.value - 1).toLong())
        find(By.res("tab_週報")).click()
        reveal(By.res("week_$week")).click()
        pause()
        reveal(By.text("連上森林")).click()
        repeat(2) { claude.fail(529, "overloaded_error", "Overloaded") }
        find(By.res("api_key_input")).text = "sk-ant-daily-life-9012"
        hideKeyboard()
        reveal(By.text("連上森林")).click()
        waitFor(By.text("再試一次"), timeout = 30_000)
        pause()
        screenshot("life-13-week-asleep")
        claude.reply("""{"good_things": ["自己做了晚餐"], "bad_things": [], "keywords": ["晚餐"], "advice": "下次小火就好，慢慢來。"}""")
        find(By.text("再試一次")).click()
        reveal(By.text("下次小火就好，慢慢來。"))
        pause()
        screenshot("life-14-week-after-retry")
        assertEquals(3, claude.requests.size)
        for (body in claude.requests) assertTrue("要整理的是挑的那一週", body.toString().contains("煮得有點焦"))
    }

    private fun stillThere(moment: String, typed: String, seen: String?) =
        kept.checkThat("$moment，打到一半的字", seen.orEmpty(), equalTo(typed))

    private fun seedYesterday() {
        val root = ObjectMapper().createObjectNode()
        root.putArray("days").addObject().apply {
            put("date", yesterday.toString())
            putArray("messages").apply {
                addObject().put("content", "出門發現機車被人刮了一大道，氣死我了").put("created_at", "${yesterday}T10:05:00+08:00")
                addObject().put("content", "同事偷偷幫我訂了蛋糕慶生，好開心，差點哭出來").put("created_at", "${yesterday}T20:40:00+08:00")
            }
        }
        container.diary.import(root.toString())
    }

    private companion object {
        // 以下兩份是 Opus 5.6（effort medium）收到同樣的訊息、同一份 prompt 與 schema 時的原文
        const val YESTERDAY = """{"diary": "早上出門，發現機車被人刮了一大道，氣死我了。\n\n晚上，才知道同事偷偷幫我訂了蛋糕慶生。好開心，差點哭出來。", "emotion": "happy", "tree_reply": "你回來了，這一天我替你留著。一出門就看見機車被刮了一大道，那股氣，換作誰都會湧上來，放在我這裡就好。後來，有人偷偷記得你的日子，為你訂了蛋糕。你說差點哭出來，我聽見那份開心有多滿。生氣是真的，被放在心上也是真的，我把它們都收進年輪裡了。生日快樂。", "memory": ["有位同事會偷偷訂蛋糕為使用者慶生，讓他很感動。"], "keywords": ["機車被人刮", "偷偷訂了蛋糕", "慶生", "差點哭出來"]}"""

        const val TODAY = """{"diary": "今天早上收到錄取通知了，好開心！！中午跟媽媽視訊報喜，她比我還激動。\n\n晚上卻跟最好的朋友大吵一架，很難過。其實我也有不對，話說得太重了。明天想跟他道歉。", "emotion": "sad", "tree_reply": "收到錄取通知的那份開心，還有媽媽在視訊那頭比你更激動的樣子，我都替你收在枝葉間了。只是夜裡和最好的朋友大吵一架，心一下子沉了下來，一定很不好受。你說自己話說得太重，也想著明天要跟他道歉，我聽見了你有多在乎他。今天的歡喜和難過都是真的，都可以放在我這裡，我陪你靜靜待一會兒。", "memory": ["收到了錄取通知，非常開心", "和最好的朋友大吵一架，覺得自己話說得太重，想跟他道歉"], "keywords": ["錄取通知", "跟媽媽視訊", "大吵一架", "道歉"]}"""
    }
}
