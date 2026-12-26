package com.twtrubiks.treesay

import android.system.ErrnoException
import android.system.OsConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

private const val PHOTO_UNREADABLE = "這張照片讀不到，換一張試試 🌙"
private const val PHOTO_COMING = "照片還在過來的路上，等它到了再種 🌱 不想等的話，按旁邊的 ✕"

private enum class Overlay { NONE, GROWING, DONE }

/** 種樹要請 Claude 幫忙，還沒有 key 的時候，請使用者給一把時說的話。 */
const val PLANT_NEEDS_KEY = "種樹要請 Claude 幫忙，把今天說的話整理成日記、回你一段話。先給樹一把 Claude API key。"

/**
 * 首頁：白天把碎片隨手丟給樹，晚上種下今天的樹。跟網頁版 `TodayView.vue` 同一套節奏：
 * 白天只收集、不回應；種樹按鈕沒話時沉睡、有話後等著、入夜亮起——是邀請，不是提醒。
 * 沒有 key 也能寫，按下種樹時才請使用者給 key（[needKeyToPlant]）；給完回到這裡，
 * [pendingPlant] 是剛剛要種的那天，接著種下去。
 */
@Composable
fun TodayScreen(
    draft: Draft,
    onOpenDay: (LocalDate) -> Unit,
    onOpenSettings: () -> Unit,
    pendingPlant: LocalDate?,
    onPendingPlantTaken: () -> Unit,
    needKeyToPlant: (reason: String, date: LocalDate) -> Unit,
) {
    val context = LocalContext.current
    val container = context.container
    val diary = container.diary
    val scope = rememberCoroutineScope()
    val sky = LocalSky.current
    val reduceMotion = LocalReduceMotion.current

    var today by remember { mutableStateOf<TodayView?>(null) }
    // 轉螢幕時不能丟：樹正在回話的時候轉了一下，回話就不見了
    var overlay by rememberSaveable { mutableStateOf(Overlay.NONE) }
    var error by remember { mutableStateOf<String?>(null) }
    var damaged by remember { mutableStateOf(false) }
    // 上次沒讀到日記，畫面可能是舊的、甚至是空的
    var unread by remember { mutableStateOf(false) }
    // 按了 ✕、還沒確定要不要收回的那一則
    var retracting by remember { mutableStateOf<String?>(null) }
    var greeting by remember { mutableStateOf(Format.greeting(LocalDateTime.now().toLocalTime())) }
    var nudge by remember { mutableStateOf(0) }
    val composerFocus = remember { FocusRequester() }
    val scroll = rememberScrollState()

    suspend fun reload() {
        unread = true
        val (view, broken) = withContext(Dispatchers.IO) { diary.today() to container.damageToTell() }
        today = view
        damaged = broken
        unread = false
    }

    /**
     * 把輸入框裡的話和照片存進今天。沒有東西要存也算成功；存不進去的話東西留在輸入框，回 false。
     * 拿著 [Draft.sending] 才能叫（連點「丟給樹」、剛送出就按種樹）：後到的等前一份存完，那時輸入框已經空了。
     */
    suspend fun keepDraft(): Boolean {
        val typed = draft.input
        val text = typed.trim()
        val photo = draft.photo
        if (text.isEmpty() && photo == null) return true
        return try {
            // 存進去和清空輸入框要一起做完：中途切去別頁的話，回來那句話不能又躺在輸入框裡
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) {
                    diary.send(text, photo?.let(draft::photoFile)?.let { NewPhoto(it.readBytes(), ".${it.extension}") })
                }
                // 照片存進去要一下子，這段時間又打的字、換的照片是下一則，不能一起清掉
                draft.input = draft.input.removePrefix(typed)
                if (draft.photo == photo) draft.dropPhoto()
                draft.stopAnswering()
            }
            reload()
            true
        } catch (e: TreeSayException) {
            error = e.message
            false
        } catch (e: IOException) {
            error = PHOTO_UNREADABLE
            false
        }
    }

    /**
     * 改到一半的那則照現在的樣子存好。沒改，或整句被清空（想整句拿掉請用收回）：安靜退出，不打擾也不報錯。
     * 存不進去的話輸入框留著，改好的字不能不見。一樣要拿著 [Draft.sending] 才能叫。
     */
    suspend fun keepEdit(): Boolean {
        val message = today?.day?.messages?.firstOrNull { it.id == draft.editingId }
        val text = draft.editText.trim()
        draft.editingId = null
        if (message == null || text == message.content || (text.isEmpty() && message.photo == null)) return true
        return try {
            withContext(NonCancellable + Dispatchers.IO) { diary.edit(message.id, text) }
            reload()
            true
        } catch (e: TreeSayException) {
            draft.editingId = message.id
            error = e.message
            false
        }
    }

    suspend fun follow(date: LocalDate, workId: java.util.UUID) {
        val failure = PlantWorker.await(context, workId)
        PlantWorker.takeFailure(date)
        try {
            reload()
        } catch (e: TreeSayException) {
            overlay = Overlay.NONE
            error = failure?.message ?: e.message
            return
        }
        if (failure == null && today?.day?.date != date) {
            // 等樹長的時候跨過了凌晨 4:00：首頁已經是新的一天，樹長在昨天，帶人去看它
            overlay = Overlay.NONE
            onOpenDay(date)
        } else if (failure == null) {
            overlay = Overlay.DONE
        } else {
            overlay = Overlay.NONE
            if (failure.kind == TreeSayException.Kind.KEY_MISSING || failure.kind == TreeSayException.Kind.KEY_INVALID) {
                needKeyToPlant(failure.message.orEmpty(), date)
            } else {
                error = failure.message
            }
        }
    }

    fun plant() {
        val day = today?.day ?: return
        val date = day.date
        if (draft.takingPhoto) {
            // 照片從雲端過來可能要很久。先蓋上「樹正在長大」的話，會連不等它的 ✕ 都按不到
            error = PHOTO_COMING
            return
        }
        // 種下之後就不能再說、再改了：改到一半的那則、輸入框裡還沒送出的那句，先一起收下。
        // 還沒有 key 也一樣：拿到 key 時可能過了凌晨 4:00，沒先收下的話，那句就不在要種的那一天裡
        val hasKey = container.keyStore.get() != null
        if (hasKey) overlay = Overlay.GROWING
        // 上一次的話還掛著就再按，又是同一句的話，它會照上一次的時間很快就不見
        error = null
        scope.launch {
            var kept = false
            val work = withContext(NonCancellable) {
                draft.sending.withLock {
                    kept = day.status != DayStatus.COLLECTING || (keepEdit() && keepDraft())
                    if (kept && hasKey) PlantWorker.start(context, date) else null
                }
            }
            when {
                work != null -> follow(date, work)
                kept -> needKeyToPlant(PLANT_NEEDS_KEY, date)
                else -> overlay = Overlay.NONE
            }
        }
    }

    // 剛給完 key 回來：接著種剛剛要種的那天
    LaunchedEffect(pendingPlant, today?.day?.date) {
        val date = today?.day?.date
        if (pendingPlant == null || date == null) return@LaunchedEffect
        if (pendingPlant == date) {
            onPendingPlantTaken()
            plant()
        } else {
            // 去拿 key 的時候跨過了凌晨 4:00：那天已經是昨天，到那天的頁面接著種
            onOpenDay(pendingPlant)
        }
    }

    // 新的一句話進來，捲到最下面讓人看到它。剛打開、收回一則的時候不捲：人正在看的地方不要自己跑掉
    var shownMessages by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(today?.day?.messages?.size) {
        val size = today?.day?.messages?.size ?: return@LaunchedEffect
        val before = shownMessages
        shownMessages = size
        if (before != null && size > before) {
            delay(80)
            scroll.animateScrollTo(scroll.maxValue)
        }
    }

    LaunchedEffect(Unit) {
        // 正在種的那份工作要先問、再讀日記：反過來的話，中間剛好種完，畫面會停在種下之前。
        // 不能只看日記的狀態——剛按下種樹就轉螢幕的話，工作排好了，那天還沒標成正在種
        val date = TreeDay.effectiveDate(LocalDateTime.now())
        // 剛按下送出或種樹就轉螢幕、切頁：等那一份收好再看，不然畫面上會少一則、或沒接上正在種的樹
        val work = draft.sending.withLock { PlantWorker.running(context, date) }
        try {
            reload()
        } catch (e: TreeSayException) {
            // 日記本剛被發現壞了的話，這時已經換成空的一本，再讀一次就讀得到
            runCatching { reload() }.onFailure { error = Diary.TREE_ASLEEP }
        }
        val status = today?.day?.status
        overlay = when {
            // 上次種到一半就離開了：樹還在長的話接著等它
            work != null || status == DayStatus.PLANTING -> Overlay.GROWING
            // 等的時候轉了螢幕，轉完已經長好：接著給人看樹的回話
            status == DayStatus.PLANTED && overlay != Overlay.NONE -> Overlay.DONE
            // 昨晚看完樹的回話就睡了，隔天回來：今天還沒種，不能停在一張空的回話上
            else -> Overlay.NONE
        }
        // 等的時候切去別頁、樹沒種成：回來要說得出為什麼，不然看起來像從沒按過
        if (work != null) follow(date, work) else PlantWorker.takeFailure(date)?.let { error = it.message }
    }

    // 每分鐘、以及每次回到畫面上對一次日期。只靠計時不夠：手機睡著時它也停著，
    // 早上打開會先看到昨天那一頁，過一會兒才自己跳成今天
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val shown = today?.day?.date
                val stale = shown != null && shown != TreeDay.effectiveDate(LocalDateTime.now())
                if (overlay == Overlay.NONE && (stale || unread)) {
                    runCatching { reload() }
                }
                greeting = Format.greeting(LocalDateTime.now().toLocalTime())
                delay(60_000)
            }
        }
    }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    // 抄到一半切頁、按返回鍵，也要把它抄完
                    withContext(NonCancellable) { draft.takePhoto(uri) }
                } catch (e: IOException) {
                    error = if ((e.cause as? ErrnoException)?.errno == OsConstants.ENOSPC) Diary.NO_SPACE else PHOTO_UNREADABLE
                }
            }
        }
    }

    fun act(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                reload()
            } catch (e: TreeSayException) {
                error = e.message
            }
        }
    }

    // 正在打字的是哪一則改到一半的話
    var focusedEdit by remember { mutableStateOf<String?>(null) }

    val view = today
    Box(Modifier.fillMaxSize()) {
        if (view != null) {
            val day = view.day
            val collecting = day.status == DayStatus.COLLECTING
            val planted = day.status == DayStatus.PLANTED
            val hasMessages = day.messages.isNotEmpty()
            val evening = sky.night

            Column(Modifier.fillMaxSize()) {
                Column(
                    Modifier
                        .weight(1f)
                        .verticalScroll(scroll)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Format.dateLabel(day.date), color = InkMute, fontSize = 15.sp)
                        Spacer(Modifier.weight(1f))
                        // 設定是工具，不是這個 App 想讓人每天看的東西：放小字
                        QuietLink("設定", onClick = onOpenSettings)
                    }
                    Text(
                        if (planted) "今天的樹已經種下了" else greeting,
                        color = Ink,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Serif,
                    )
                    if (!planted) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            // 樹隨訊息數慢慢長大（中性樹，種樹後才有情緒）。起點 48dp：再小，風和來訪者就看不見了
                            val treeWidth by animateDpAsState(
                                (48f + day.messages.size * 5.25f).coerceAtMost(90f).dp,
                                tween(if (reduceMotion) 0 else 800),
                                label = "treeWidth",
                            )
                            EmotionTree(width = treeWidth, breathe = hasMessages, idle = true, seasonal = true)
                            HGap(16.dp)
                            // 打好了還沒送出也算有話：按下去會一起收下
                            val hasWords = hasMessages || draft.input.isNotBlank() || draft.photo != null
                            if (collecting) PlantButton(hasWords, lit = evening && hasWords, onClick = ::plant)
                        }
                    }
                    Gap(18.dp)

                    if (damaged) {
                        Card {
                            BodyText(Diary.DAMAGED, size = 17)
                            QuietLink("知道了", Modifier.padding(top = 6.dp)) {
                                container.damageTold()
                                damaged = false
                            }
                        }
                        Gap(18.dp)
                    }

                    if (collecting && !draft.isHidden(day.date)) {
                        QuestionCard(
                            day.question,
                            onTalk = {
                                // 按鈕說了「這個」，寫的時候就得看得到是什麼：把問題留在輸入框上方
                                draft.answer(day.date)
                                composerFocus.requestFocus()
                                nudge++
                            },
                            onHide = { draft.hideQuestion(day.date) },
                        )
                        Gap(18.dp)
                    }

                    // 前一兩天留了話沒收尾：遞一個安靜的邀請，不是待辦。今天種完就不再出現
                    val candidate = view.backfillCandidate
                    if (collecting && candidate != null) {
                        val word = if (ChronoUnit.DAYS.between(candidate, day.date) == 1L) "昨天" else "前天"
                        QuietLink("${word}說的話還放著，想替它種棵樹嗎 🌱", size = 16) { onOpenDay(candidate) }
                        Gap(14.dp)
                    }

                    if (planted) {
                        PlantedDiary(day)
                        Gap(18.dp)
                        Text("新的想法，留到明天的樹。明天見 🌙", color = InkMute, fontSize = 15.sp)
                    } else {
                        for (m in day.messages) {
                            MessageRow(
                                message = m,
                                editable = collecting,
                                editing = draft.editingId == m.id,
                                editText = draft.editText,
                                onEditText = { draft.editText = it },
                                onStartEdit = {
                                    retracting = null
                                    scope.launch {
                                        draft.sending.withLock {
                                            // 上一則改到一半就來改這一則：上一則先照現在的樣子收好
                                            if (keepEdit()) {
                                                draft.editText = m.content
                                                draft.editingId = m.id
                                            }
                                        }
                                    }
                                },
                                onSaveEdit = { scope.launch { draft.sending.withLock { keepEdit() } } },
                                onCancelEdit = { draft.editingId = null },
                                onEditFocus = { focused ->
                                    if (focused) focusedEdit = m.id else if (focusedEdit == m.id) focusedEdit = null
                                },
                                retracting = retracting == m.id,
                                onAskRetract = { retracting = m.id },
                                onKeep = { retracting = null },
                                onRetract = {
                                    retracting = null
                                    act { withContext(Dispatchers.IO) { diary.retract(m.id) } }
                                },
                            )
                        }
                    }
                }

                if (collecting) {
                    // 正在改前面說過的話、鍵盤又開著：橫著拿或小手機放不下兩個輸入框，下面這個先讓開。
                    // 只是先不放上畫面，沒有拿掉：按「聊聊這個」還接得到游標，打到一半的字和照片也都在
                    val giveWay = focusedEdit != null && focusedEdit == draft.editingId &&
                        WindowInsets.isImeVisible && LocalConfiguration.current.screenHeightDp < 700
                    Column(
                        Modifier
                            .layout { measurable, constraints ->
                                val composer = measurable.measure(constraints)
                                if (giveWay) layout(composer.width, 0) {} else layout(composer.width, composer.height) { composer.place(0, 0) }
                            }
                            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    ) {
                        Composer(
                            input = draft.input,
                            onInput = { draft.input = it },
                            answering = day.question.takeIf { draft.isAnswering(day.date) },
                            onDropAnswering = draft::stopAnswering,
                            photo = draft.photo?.let(draft::photoFile),
                            takingPhoto = draft.takingPhoto,
                            onPickPhoto = {
                                pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                            onClearPhoto = { if (draft.takingPhoto) draft.giveUpPhoto() else draft.dropPhoto() },
                            onSend = {
                                scope.launch {
                                    // 照片可能要等很久。等的時候不佔著鎖，不然連改別則的字都沒反應
                                    draft.photoTaken()
                                    draft.sending.withLock { keepDraft() }
                                }
                            },
                            focus = composerFocus,
                            nudge = nudge,
                        )
                        // 入夜後把動線縫起來：寫字的地方在下面，收工的按鈕在上面
                        Text(
                            if (evening && hasMessages) {
                                "說得差不多了的話，上面可以種下今天的樹 🌱"
                            } else {
                                "沒有字數要求，寫一句話也可以，什麼都不寫也沒關係。"
                            },
                            Modifier.padding(start = 6.dp, top = 8.dp),
                            color = InkMute,
                            fontSize = 14.sp,
                        )
                    }
                }
            }

            if (overlay != Overlay.NONE) {
                PlantOverlay(
                    day = day,
                    done = overlay == Overlay.DONE,
                    onRetry = ::plant,
                    onClose = {
                        overlay = Overlay.NONE
                        // 樹的回話開著過了夜：關掉時首頁要換到新的一天
                        act {}
                    },
                )
            }
        }
        Toast(error) { error = null }
    }
}

/** 三個狀態陪一天走：還沒有話時沉睡、有話後等著、入夜亮起。 */
@Composable
private fun PlantButton(hasWords: Boolean, lit: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val background by animateColorAsState(if (lit) Accent else Color.Transparent, tween(300), label = "lit")
    Text(
        "種下今天的樹 🌱",
        Modifier
            .alpha(if (hasWords) 1f else 0.35f)
            .clip(shape)
            .background(background, shape)
            .border(1.dp, Accent, shape)
            .clickable(enabled = hasWords, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        color = if (lit) AccentContrast else Accent,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun QuestionCard(question: String, onTalk: () -> Unit, onHide: () -> Unit) {
    Card {
        BodyText(question, size = 17)
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            // 「說話」跟「算了」不該長得一樣重——一個很累的人要能一眼看到說話在哪
            Pill("聊聊這個", onClick = onTalk)
            HGap(8.dp)
            QuietLink("先不想", size = 16, onClick = onHide)
        }
    }
}

@Composable
private fun PlantedDiary(day: DayView) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 種下後樹還是活的：呼吸、隨風擺。不開季節——情緒色不讓季節蓋，也就不讓它掉自己的葉子
            EmotionTree(emotion = day.emotion, width = 30.dp, breathe = true, idle = true)
            HGap(10.dp)
            day.emotion?.let { Text(it.label, color = InkSoft, fontSize = 15.sp, fontWeight = FontWeight.Medium) }
        }
        Gap(12.dp)
        Text(day.diary.orEmpty(), color = Ink, fontSize = 17.sp, lineHeight = 32.sp)
    }
    Gap(18.dp)
    TreeReply { BodyText(day.treeReply.orEmpty()) }
}

@Composable
private fun MessageRow(
    message: MessageView,
    editable: Boolean,
    editing: Boolean,
    editText: String,
    onEditText: (String) -> Unit,
    onStartEdit: () -> Unit,
    onSaveEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onEditFocus: (Boolean) -> Unit,
    retracting: Boolean,
    onAskRetract: () -> Unit,
    onKeep: () -> Unit,
    onRetract: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalAlignment = Alignment.End) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (editable && !editing) {
                // 改字與收回：平時淡淡的、不搶話，但看得見——完全隱形的話，打錯字的人只會以為說出去就改不了了
                QuietLink("✎", color = InkFaint, size = 16, describe = "改這句話", onClick = onStartEdit)
                QuietLink("✕", color = InkFaint, size = 15, describe = "收回這句話", onClick = onAskRetract)
                HGap(2.dp)
            }
            if (editing) {
                // 改字：泡泡原地變輸入框，不彈視窗——一句打錯的話不值得一個對話框
                val focus = remember { FocusRequester() }
                val whole = remember { BringIntoViewRequester() }
                Column(
                    Modifier
                        .bringIntoViewRequester(whole)
                        .widthIn(max = 300.dp)
                        .background(BgBubbleUser, UserBubbleShape)
                        .border(2.dp, Accent, UserBubbleShape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    message.photo?.let { PhotoThumb(it, Modifier.widthIn(max = 200.dp).padding(bottom = 6.dp)) }
                    BasicTextField(
                        editText,
                        onEditText,
                        Modifier.focusRequester(focus).onFocusChanged { onEditFocus(it.isFocused) }.testTag("edit_input"),
                        textStyle = TextStyle(color = InkStrong, fontSize = 17.sp, lineHeight = 28.sp),
                        cursorBrush = SolidColor(Accent),
                    )
                    Row(Modifier.padding(top = 6.dp)) {
                        QuietLink("改好", color = AccentDeep, size = 14, onClick = onSaveEdit)
                        QuietLink("不改了", size = 14, onClick = onCancelEdit)
                    }
                }
                LaunchedEffect(Unit) { focus.requestFocus() }
                // 鍵盤滑上來時系統只顧著讓游標看得見，「改好」會留在鍵盤後面
                val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
                LaunchedEffect(keyboard) { if (keyboard > 0) whole.bringIntoView() }
            } else {
                UserBubble(message, Modifier.widthIn(max = 280.dp))
            }
        }
        if (retracting && editable && !editing) {
            // 收回就真的拿不回來了，而 ✕ 又小、又緊貼著 ✎：問一次，問在別的位置，連點兩下也不會誤觸
            Row(Modifier.comesIntoView(), verticalAlignment = Alignment.CenterVertically) {
                Text("要收回這句嗎？", color = InkSoft, fontSize = 14.sp)
                QuietLink("收回", color = AccentDeep, size = 14, onClick = onRetract)
                QuietLink("留著", size = 14, onClick = onKeep)
            }
        } else {
            Text(
                "${Format.time(message.createdAt)} · 樹已經收下",
                Modifier.padding(top = 3.dp, end = 4.dp),
                color = InkMute,
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun Composer(
    input: String,
    onInput: (String) -> Unit,
    answering: String?,
    onDropAnswering: () -> Unit,
    photo: File?,
    takingPhoto: Boolean,
    onPickPhoto: () -> Unit,
    onClearPhoto: () -> Unit,
    onSend: () -> Unit,
    focus: FocusRequester,
    nudge: Int,
) {
    // 手機橫著拿、鍵盤開著時只剩窄窄一條：照片、字、按鈕排成一列，才看得到自己在寫什麼
    val compact = LocalConfiguration.current.screenHeightDp < 480
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // 「聊聊這個」按下後的微光，1.6 秒後自己退掉
    var glowing by remember { mutableStateOf(false) }
    LaunchedEffect(nudge) {
        if (nudge > 0) {
            glowing = true
            delay(1600)
            glowing = false
        }
    }
    val shape = RoundedCornerShape(22.dp)
    // 游標在寫字的地方，框就跟著醒過來——很淡，是「我在聽」不是「請填寫」
    val border by animateColorAsState(
        when {
            glowing -> Accent
            focused -> ComposerFocus
            else -> Border
        },
        tween(500),
        label = "composerBorder",
    )
    val glow by animateFloatAsState(if (glowing) 1f else 0f, tween(500), label = "glow")
    BoxWithConstraints {
        // 小手機開著鍵盤：先替正在寫的字留兩行，題目和照片分剩下的，不然會看不到自己在寫什麼
        var photoHeight = 96.dp
        val questionLines = with(LocalDensity.current) {
            // 系統字體放大時行高是跟著字的大小等比例放大的，直接把行高的 sp 換成 dp 會算得太少
            val line = 15.sp.toDp() * (22f / 15f)
            val writing = 17.sp.toDp() * (27f / 17f) * 2
            // 94dp 是上下留白、按鈕那一列、題目下面的空隙；照片下面還有 10dp
            val spare = maxHeight - 94.dp - writing
            val hasPhoto = photo != null && !takingPhoto
            if (hasPhoto && answering != null && spare < line * 3 + 106.dp) photoHeight = 48.dp
            ((spare - if (hasPhoto) photoHeight + 10.dp else 0.dp) / line).toInt().coerceAtLeast(1)
        }
        Column(
            Modifier
                .fillMaxWidth()
                .shadow((6 * glow).dp, shape, ambientColor = Accent, spotColor = Accent)
                .background(BgCard, shape)
                .border(1.dp, border, shape)
                .padding(horizontal = 18.dp, vertical = if (compact) 6.dp else 14.dp),
        ) {
            if (answering != null) {
                // 正在回應的問題：淡引用，不是待填欄位——沒有底色、沒有邊框、隨手可拿掉
                Row(Modifier.padding(bottom = if (compact) 0.dp else 10.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 3.dp).size(2.dp, if (compact) 18.dp else 34.dp).background(BorderSoft))
                    HGap(8.dp)
                    Text("正在回應", color = InkFaint, fontSize = 13.sp)
                    HGap(6.dp)
                    Text(
                        answering,
                        Modifier.weight(1f),
                        color = InkSoft,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        fontFamily = FontFamily.Serif,
                        maxLines = if (compact) 1 else questionLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                    QuietLink("✕", color = InkFaint, size = 13, describe = "不回應這一題", onClick = onDropAnswering)
                }
            }
            if (takingPhoto) {
                Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("照片正在過來……", color = InkFaint, fontSize = 13.sp)
                    QuietLink("✕", color = InkFaint, size = 13, describe = "不等這張照片", onClick = onClearPhoto)
                }
            }
            if (compact) {
                Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
                    if (photo != null && !takingPhoto) {
                        PickedPhoto(photo, maxHeight = 48.dp, onClear = onClearPhoto)
                        HGap(10.dp)
                    }
                    Words(input, onInput, focus, interaction, Modifier.weight(1f))
                    HGap(8.dp)
                    ComposerButtons(onPickPhoto, onSend)
                }
            } else {
                if (photo != null && !takingPhoto) {
                    PickedPhoto(photo, maxHeight = photoHeight, onClear = onClearPhoto)
                    Gap(10.dp)
                }
                // 字最後才分高度：字很長也不能把「丟給樹」擠出畫面
                Words(input, onInput, focus, interaction, Modifier.weight(1f, fill = false))
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                    ComposerButtons(onPickPhoto, onSend)
                }
            }
        }
    }
}

@Composable
private fun Words(
    input: String,
    onInput: (String) -> Unit,
    focus: FocusRequester,
    interaction: MutableInteractionSource,
    modifier: Modifier,
) {
    Box(modifier) {
        if (input.isEmpty()) Text("想說什麼都可以，樹在聽……", color = InkMute, fontSize = 17.sp)
        // 輸入框跟著字長高，上限約 8 行：再高會把上面的訊息擠掉，佔滿螢幕的輸入框本身就是在催人寫滿它
        BasicTextField(
            input,
            onInput,
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp, max = 220.dp)
                .focusRequester(focus)
                .testTag("composer_input"),
            textStyle = TextStyle(color = Ink, fontSize = 17.sp, lineHeight = 27.sp),
            cursorBrush = SolidColor(Accent),
            interactionSource = interaction,
        )
    }
}

@Composable
private fun ComposerButtons(onPickPhoto: () -> Unit, onSend: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "📷",
            Modifier
                .alpha(0.7f)
                .clip(CircleShape)
                .clickable(onClick = onPickPhoto)
                .semantics { contentDescription = "加一張照片" }
                .padding(8.dp)
                .testTag("photo_button"),
            fontSize = 21.sp,
        )
        HGap(8.dp)
        Pill("丟給樹", onClick = onSend)
    }
}

/** 還沒送出的照片預覽，右上角可以拿掉。 */
@Composable
private fun PickedPhoto(file: File, maxHeight: Dp, onClear: () -> Unit) {
    val image by produceState<ImageBitmap?>(null, file) {
        value = PhotoPrep.thumbnail(file, 400)?.asImageBitmap()
    }
    Box {
        image?.let {
            // 全景照很寬，橫著排時不能把輸入框擠掉
            Image(it, null, Modifier.sizeIn(maxWidth = maxHeight * 2, maxHeight = maxHeight).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Fit)
        }
        Text(
            "✕",
            Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(22.dp)
                .background(InkSoft, CircleShape)
                .clickable(onClick = onClear)
                .semantics { contentDescription = "拿掉照片" }
                .padding(top = 1.dp),
            color = BgCard,
            fontSize = 13.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/**
 * 種樹的全螢幕畫面：最後一句話陪著等待；日記出來後淡出——話被樹收進日記裡了。
 * 長的時候不能關（樹會在背景種完），長好了才給「今天先到這裡」。
 */
@Composable
private fun PlantOverlay(day: DayView, done: Boolean, onRetry: () -> Unit, onClose: () -> Unit) {
    BackHandler { if (done) onClose() }
    var replyTyped by rememberSaveable(done) { mutableStateOf(false) }
    val last = day.messages.lastOrNull()
    val lastAlpha by animateFloatAsState(if (done) 0f else 1f, tween(800), label = "absorbed")
    val footerAlpha by animateFloatAsState(if (!done || replyTyped) 1f else 0f, tween(800), label = "footer")
    Box(
        Modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF80512F), Color(0xFF421C19))))
            // 吃掉點擊，不讓底下的首頁被點到
            .clickable(remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (last != null && last.content.isNotEmpty()) {
                Text(
                    last.content,
                    Modifier
                        .align(Alignment.End)
                        .alpha(lastAlpha)
                        .widthIn(max = 300.dp)
                        .background(Color(0xE6F3EADD), UserBubbleShape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    color = Ink,
                    fontSize = 17.sp,
                    lineHeight = 27.sp,
                    // 說得再長也只露前幾行：全放出來的話，樹和收工的按鈕會被推到畫面外
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Gap(24.dp)
            GrowingTree()
            if (!done) {
                Gap(24.dp)
                Text("樹正在慢慢長大……", color = Color(0xFFF7F1E7), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Serif)
                Gap(8.dp)
                Text("深呼吸一下，等待也是今天的一部分。", color = Color(0xB3E5DDD0), fontSize = 16.sp)
            } else {
                Gap(24.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xF5FCF8F1), RoundedCornerShape(18.dp))
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        EmotionTree(emotion = day.emotion, width = 26.dp)
                        HGap(8.dp)
                        day.emotion?.let { Text(it.label, color = InkSoft, fontSize = 15.sp, fontWeight = FontWeight.Medium) }
                    }
                    Gap(8.dp)
                    Text(day.diary.orEmpty(), color = Ink, fontSize = 17.sp, lineHeight = 30.sp)
                }
                Gap(20.dp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TreeAvatar()
                    Box(
                        Modifier
                            .background(Color(0xF5FCF8F1), TreeBubbleShape)
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                    ) { TypeWriter(day.treeReply.orEmpty(), onDone = { replyTyped = true }) }
                }
            }
            Gap(36.dp)
            if (done) {
                Text(
                    "這棵樹種好了，今天先到這裡 🌙",
                    Modifier
                        .alpha(footerAlpha)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0x26FBF4EA))
                        .border(1.dp, Color(0x59FBF4EA), RoundedCornerShape(20.dp))
                        .clickable(enabled = replyTyped, onClick = onClose)
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    color = Color(0xFFFBF4EA),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            } else {
                QuietLink("等太久了嗎？再種一次", color = Color(0x99E5DDD0), size = 15, onClick = onRetry)
            }
        }
    }
}
