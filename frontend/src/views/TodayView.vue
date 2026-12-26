<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'

import { ApiError, FALLBACK_MESSAGE, messageOf } from '@/api'
import EmotionTree from '@/components/EmotionTree.vue'
import TypeWriter from '@/components/TypeWriter.vue'
import {
  answeringOn,
  type DraftPhoto,
  dropPhoto,
  editingId,
  editText,
  input,
  photo,
  pickPhoto,
  questionHiddenOn,
} from '@/draft'
import { EMOTION_META } from '@/emotions'
import { reduceMotion } from '@/motion'
import {
  effectiveDateNow,
  formatDateLabel,
  formatTime,
  greetingForNow,
  isSubmitKey,
  parseDate,
} from '@/format'
import { sky } from '@/season'
import { useTodayStore } from '@/stores/today'
import type { MessageOut } from '@/types'

const store = useTodayStore()

const textareaRef = ref<HTMLTextAreaElement | null>(null)
const composerRef = ref<HTMLElement | null>(null)
const editRef = ref<HTMLTextAreaElement | null>(null)
const fileInputRef = ref<HTMLInputElement | null>(null)
// 「聊聊這個」按下去要看得見：輸入框被 chat-spacer 推到頁尾，
// 只做 focus 的話畫面毫無動靜，等於按了沒反應
const composerNudge = ref(false)
let nudgeTimer: ReturnType<typeof setTimeout> | undefined
// 按了 ✕、還沒確定要不要收回的那一則
const retractingId = ref<number | null>(null)

// 種樹按鈕跟著一天的節奏：入夜且說過話才暖起來。入夜看 season.ts 的 sky，
// 跟首頁的樹同一個節拍，開著跨過 18:00 時一起入夜
const evening = computed(() => sky.value.night)
// 每分鐘對一次日期——頁面開著跨過凌晨 4:00 的話，day 還停在前一天，不重抓就寫不了今天
const minuteTimer = setInterval(reloadIfStale, 60_000)
// 樹在別處長著的時候（種到一半重新整理、切走再回來、另一個分頁按的），等它長好
const growTimer = setInterval(() => {
  if (day.value?.status === 'planting') load()
}, 2_000)

// 種樹全螢幕流程：none → growing →（成功）done
const overlay = ref<'none' | 'growing' | 'done'>('none')
const replyTyped = ref(false)

const error = ref<string | null>(null)
const loadError = ref<string | null>(null)

const day = computed(() => store.today)
const isCollecting = computed(() => day.value?.status === 'collecting')
const isPlanted = computed(() => day.value?.status === 'planted')
const emotionMeta = computed(() =>
  day.value?.emotion ? EMOTION_META[day.value.emotion] : null,
)
// 按下「聊聊這個」後，把問題留在輸入框上方——按鈕說了「這個」，
// 寫的時候就得看得到「這個」是什麼。送出後自動退場，不留成待辦
const answering = computed(() =>
  day.value && answeringOn.value === day.value.date ? day.value.question : null,
)
const questionHidden = computed(() => questionHiddenOn.value === day.value?.date)
// 打好還沒送出的也算說過話：按下種樹會先替它送出去
const hasWords = computed(
  () => !!day.value?.messages.length || !!input.value.trim() || !!photo.value,
)
// 等待畫面陪著的最後一句話；最後一則只有照片時，往前找有字的
const lastWords = computed(
  () => day.value?.messages.filter((m) => m.content).at(-1)?.content,
)
// 補種邀請怎麼稱呼那一天：窗口只有兩天，不是昨天就是前天
const backfillLabel = computed(() => {
  const target = day.value?.backfill_candidate
  if (!target) return null
  const diff = Math.round(
    (parseDate(effectiveDateNow()).getTime() - parseDate(target).getTime()) / 86_400_000,
  )
  return diff === 1 ? '昨天' : '前天'
})

// 樹隨訊息數慢慢長大（中性樹，種樹後才有情緒）。
// 起點 48px：再小風和來訪者就看不見了，34px 的樹頂被風推也只動 3px。
// 起點拉高了每則就長少一點，跟從 34px 起算時一樣第 8 則才長到 90px
const treeWidth = computed(() => {
  const n = day.value?.messages.length ?? 0
  return Math.min(48 + n * 5.25, 90)
})

onMounted(() => {
  // 筆電睡眠時 timer 不會跑，回到分頁那一刻先對一次日期，不讓過期畫面多留一分鐘
  document.addEventListener('visibilitychange', onVisibilityChange)
  load()
})

onUnmounted(() => {
  clearTimeout(nudgeTimer)
  clearInterval(minuteTimer)
  clearInterval(growTimer)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})

async function load() {
  try {
    await store.load()
    loadError.value = null
  } catch (e) {
    // 手上還有畫面就不打擾，下一次節拍會再試
    loadError.value = messageOf(e)
    return
  }
  // 改到一半的那則已經不在了（別的分頁收回了、樹種下了、換了一天）
  if (editingId.value && !(isCollecting.value && editingMessage())) cancelEdit()
}

watch(
  () => day.value?.status,
  (now) => {
    if (now === 'planting') {
      if (overlay.value === 'none') {
        error.value = null
        replyTyped.value = false
        overlay.value = 'growing'
      }
    } else if (overlay.value === 'growing' && !store.planting) {
      overlay.value = now === 'planted' ? 'done' : 'none'
      if (now === 'collecting') error.value = FALLBACK_MESSAGE
    }
  },
  { immediate: true },
)

// 日期過期才重抓，平常的分鐘節拍不多打任何 API；種樹儀式進行中不動它
async function reloadIfStale() {
  if (overlay.value !== 'none') return
  if (store.today?.date === effectiveDateNow()) return
  await load()
}

function onVisibilityChange() {
  if (document.visibilityState === 'visible') reloadIfStale()
}

// 說出來的事失敗了：告訴使用者。409／404 是畫面過期（別的分頁已經種下、收回了），
// 重抓一次，不留一個還能寫的假象
async function fail(e: unknown) {
  error.value = messageOf(e)
  if (e instanceof ApiError && (e.status === 409 || e.status === 404)) await load()
}

// 輸入框跟著字長高。固定兩行的話，打到第三行就開始往上滾——寫的人看不見
// 自己剛剛說了什麼。上限 320px（約 10 行）：再高會把上面的訊息擠掉，
// 一個佔滿螢幕的輸入框本身就是在催人寫滿它
const COMPOSER_MAX_HEIGHT = 320

function autosizeComposer() {
  const el = textareaRef.value
  if (!el) return
  el.style.height = 'auto'
  // 先量再設：設完 height 之後 scrollHeight 就被上限夾住了，判斷會失準
  const needed = el.scrollHeight
  el.style.height = `${Math.min(needed, COMPOSER_MAX_HEIGHT)}px`
  // 沒滿之前不讓捲軸露臉，否則剛好滿一行時它會閃一下
  el.style.overflowY = needed > COMPOSER_MAX_HEIGHT ? 'auto' : 'hidden'
}

// flush post：等字進了 DOM 才量得到對的高度。輸入框一出現也量一次，留著的草稿才撐得開
watch([input, textareaRef], autosizeComposer, { flush: 'post' })

let sending: Promise<boolean> | null = null

// 把框裡的東西丟給樹。沒有東西可送也算成功；失敗回 false
async function send(): Promise<boolean> {
  // 上一則還在路上就等它：順序才不會亂。它沒送成的話，字已經還回框裡，先停下來
  while (sending) if (!(await sending)) return false
  const text = input.value
  const picked = photo.value
  if (!text.trim() && !picked) return true
  // 先從框裡拿走：連按兩下不會變成兩則，送的途中也能接著打下一句
  input.value = ''
  photo.value = null
  sending = deliver(text, picked)
  const sent = await sending
  sending = null
  return sent
}

async function deliver(text: string, picked: DraftPhoto | null): Promise<boolean> {
  try {
    await store.send(text.trim(), picked?.file)
    if (picked) URL.revokeObjectURL(picked.url)
    answeringOn.value = ''
    error.value = null
    return true
  } catch (e) {
    // 沒送成：字和照片都還給輸入框，放在途中接著打的字前面
    input.value = input.value ? `${text}\n${input.value}` : text
    if (picked && !photo.value) photo.value = picked
    await fail(e)
    return false
  }
}

function onKeydown(e: KeyboardEvent) {
  if (isSubmitKey(e)) {
    e.preventDefault()
    send()
  }
}

function onPhotoChange(e: Event) {
  const el = e.target as HTMLInputElement
  const file = el.files?.[0]
  if (file) pickPhoto(file)
  // 清掉才能再挑同一張
  el.value = ''
}

// 瀏覽器自己都畫不出來的檔案（文字檔、壞掉的圖、它不認得的格式），送出去也只是一張破圖
function onPhotoUnreadable() {
  dropPhoto()
  error.value = '這個檔案樹看不懂 🍂 換一張照片試試'
}

// 收回就真的拿不回來了，而 ✕ 又小、又緊貼著 ✎：第一下只是問一聲，再按一次才收回。
// detail > 1 是連點兩下的第二下，還沒看到問句，不算答應
async function retract(m: MessageOut, e: MouseEvent) {
  if (retractingId.value !== m.id) {
    retractingId.value = m.id
    // Safari 點按鈕不會給它焦點，沒有焦點就等不到 blur，問句會一直掛著
    ;(e.currentTarget as HTMLElement).focus()
    return
  }
  if (e.detail > 1) return
  retractingId.value = null
  try {
    await store.remove(m.id)
    error.value = null
  } catch (e) {
    // 別的分頁已經收回了：結果一樣，把畫面對上就好
    if (e instanceof ApiError && e.status === 404) await load()
    else await fail(e)
  }
}

function editingMessage(): MessageOut | undefined {
  return day.value?.messages.find((m) => String(m.id) === editingId.value)
}

// 打錯字改回來：泡泡原地變輸入框。只有今天、樹還沒收下的話能改。
// 上一則改到一半就先收好，不能因為換一則就把改的字丟掉
async function startEdit(m: MessageOut) {
  if (!(await saveEdit())) return
  editText.value = m.content
  editingId.value = String(m.id)
}

function cancelEdit() {
  editingId.value = ''
  editText.value = ''
}

// 一進編輯就把游標放句尾、高度撐開，讓人直接接著改。
// 只在輸入框出現的那一刻做：每次重畫都做的話，在句子中間插字，游標會一直跳到最後面
watch(
  editRef,
  (el) => {
    if (!el) return
    el.focus()
    el.setSelectionRange(el.value.length, el.value.length)
    autosizeEdit(el)
  },
  { flush: 'post' },
)

function setEditRef(el: unknown) {
  editRef.value = el as HTMLTextAreaElement | null
}

function autosizeEdit(el: HTMLTextAreaElement) {
  el.style.height = 'auto'
  el.style.height = `${el.scrollHeight}px`
}

function onEditInput(e: Event) {
  autosizeEdit(e.target as HTMLTextAreaElement)
}

// 把改到一半的那則存好。沒人在改也算成功；失敗回 false，字留在框裡
async function saveEdit(): Promise<boolean> {
  const m = editingMessage()
  const content = editText.value.trim()
  // 沒改，或整句被清空（想整句拿掉請用收回）：安靜退出，不打擾也不報錯
  if (!m || content === m.content || (!content && !m.photo_url)) {
    cancelEdit()
    return true
  }
  try {
    await store.edit(m.id, content)
    if (editingId.value === String(m.id)) cancelEdit()
    error.value = null
    return true
  } catch (e) {
    await fail(e)
    return false
  }
}

function onEditKeydown(e: KeyboardEvent) {
  // 選字途中按 Esc 是取消選字，不是不改了
  if (e.key === 'Escape' && !e.isComposing) {
    e.preventDefault()
    cancelEdit()
  } else if (isSubmitKey(e)) {
    e.preventDefault()
    saveEdit()
  }
}

function dropAnswering() {
  answeringOn.value = ''
  textareaRef.value?.focus()
}

function focusInput() {
  answeringOn.value = day.value?.date ?? ''
  // preventScroll：讓下面的 smooth 捲動接手，否則瀏覽器會先瞬移一次
  textareaRef.value?.focus({ preventScroll: true })
  composerRef.value?.scrollIntoView({
    behavior: reduceMotion.value ? 'auto' : 'smooth',
    block: 'center',
  })
  // 連按時重新播一次微光：先關掉，下一幀再開，動畫才會重跑
  composerNudge.value = false
  clearTimeout(nudgeTimer)
  requestAnimationFrame(() => {
    composerNudge.value = true
    nudgeTimer = setTimeout(() => (composerNudge.value = false), 1600)
  })
}

let preparing = false

async function plant() {
  if (preparing || store.planting || overlay.value !== 'none') return
  preparing = true
  const date = day.value?.date
  try {
    // 改到一半的、打好還沒送出的，都是今天說的話：先收好再種
    if (!(await saveEdit()) || !(await send())) return
  } finally {
    preparing = false
  }
  // 收那句話時剛好過了凌晨四點：畫面已經換到新的一天，昨天的由補種邀請接手
  if (day.value?.date !== date || !day.value?.messages.length) return
  error.value = null
  replyTyped.value = false
  overlay.value = 'growing'
  try {
    await store.plant()
    overlay.value = 'done'
  } catch (e) {
    overlay.value = 'none'
    await fail(e)
  }
}

function closeOverlay() {
  overlay.value = 'none'
  // 剛過凌晨四點種下的是昨天的樹，看完就換到今天
  nextTick(reloadIfStale)
}
</script>

<template>
  <div v-if="day" class="page">
    <!-- 頂部：日期＋問候＋種樹按鈕 -->
    <header class="header">
      <div>
        <div class="date">{{ formatDateLabel(day.date) }}</div>
        <div class="greeting">
          {{ isPlanted ? '今天的樹已經種下了' : greetingForNow() }}
        </div>
      </div>
      <div class="header-right">
        <!-- 還沒說話時樹也在：葉子被風推著晃（idle）、隨季節與入夜換樣貌（seasonal），
             說過話才開始呼吸（breathe） -->
        <EmotionTree
          v-if="!isPlanted"
          :width="treeWidth"
          :breathe="day.messages.length > 0"
          idle
          seasonal
        />
        <!-- 三個狀態陪一天走：沒訊息時沉睡、有訊息後等著、入夜亮起。邀請，不是提醒 -->
        <button
          v-if="isCollecting"
          class="plant-btn"
          :class="{
            dormant: !hasWords,
            lit: evening && hasWords,
          }"
          :disabled="!hasWords"
          @click="plant"
        >
          種下今天的樹 🌱
        </button>
      </div>
    </header>

    <!-- 今日問題卡片（collecting 才出現） -->
    <div v-if="isCollecting && !questionHidden" class="question-card">
      <div class="question-text">{{ day.question }}</div>
      <div class="question-actions">
        <button class="q-btn primary" @click="focusInput">聊聊這個</button>
        <button class="q-btn quiet" @click="questionHiddenOn = day.date">先不想</button>
      </div>
    </div>

    <!-- 前一兩天留了話沒收尾：遞一個安靜的邀請，不是待辦——不想理它也沒關係，
         窗口過了它自己消失。今天種完樹就不再出現，收好的一天不遞新的事 -->
    <RouterLink
      v-if="isCollecting && day.backfill_candidate"
      class="backfill-invite"
      :to="`/forest/${day.backfill_candidate}`"
    >
      {{ backfillLabel }}說的話還放著，想替它種棵樹嗎 🌱
    </RouterLink>

    <!-- 已種下：日記卡片（唯讀） -->
    <div v-if="isPlanted" class="diary-area">
      <div class="diary-card">
        <div class="diary-head">
          <!-- 種下後樹還是活的：呼吸、隨風擺。不開 seasonal——
               這棵有情緒，情緒色不讓季節蓋；也就沒有來訪者，不讓它掉自己的葉子 -->
          <EmotionTree :emotion="day.emotion" :width="34" breathe idle />
          <span v-if="emotionMeta" class="emotion-label">{{ emotionMeta.label }}</span>
        </div>
        <div class="diary-text">{{ day.diary }}</div>
      </div>
      <div class="reply-row">
        <div class="tree-avatar"></div>
        <div class="reply-bubble">{{ day.tree_reply }}</div>
      </div>
      <div class="tomorrow">新的想法，留到明天的樹。明天見 🌙</div>
    </div>

    <!-- 收集中：聊天泡泡 -->
    <div v-if="!isPlanted" class="chat">
      <template v-for="m in day.messages" :key="m.id">
        <div class="bubble-row" :class="{ 'row-editing': editingId === String(m.id) }">
          <template v-if="isCollecting && editingId !== String(m.id)">
            <!-- 問要不要收回時先讓開：不然按它的那一下問句縮回去，它跟著移位，就按空了 -->
            <button
              v-if="retractingId !== m.id"
              class="msg-action"
              title="改一下這句話"
              @click="startEdit(m)"
            >
              ✎
            </button>
            <button
              class="msg-action"
              :class="{ asking: retractingId === m.id }"
              title="收回這句話"
              @click="retract(m, $event)"
              @blur="retractingId = null"
            >
              {{ retractingId === m.id ? '再按一次，就收回' : '✕' }}
            </button>
          </template>
          <!-- 改字：泡泡原地變輸入框，不彈視窗——一句打錯的話不值得一個對話框 -->
          <div v-if="editingId === String(m.id)" class="bubble editing">
            <img v-if="m.photo_url" class="bubble-photo" :src="m.photo_url" alt="" />
            <textarea
              :ref="setEditRef"
              v-model="editText"
              class="edit-input"
              rows="1"
              @input="onEditInput"
              @keydown="onEditKeydown"
            ></textarea>
            <div class="edit-hint">Enter 改好 · Esc 不改了</div>
          </div>
          <div v-else class="bubble">
            <img v-if="m.photo_url" class="bubble-photo" :src="m.photo_url" alt="" />
            <div v-if="m.content">{{ m.content }}</div>
          </div>
        </div>
        <div class="bubble-meta">{{ formatTime(m.created_at) }} · 樹已經收下</div>
      </template>
    </div>

    <div
      v-if="!isPlanted"
      class="chat-spacer"
      :class="{ grow: day.messages.length > 0 }"
    ></div>

    <!-- 輸入區 -->
    <div v-if="isCollecting" ref="composerRef" class="composer" :class="{ nudge: composerNudge, quiet: reduceMotion }">
      <!-- 按了「聊聊這個」才出現：讓「這個」在寫的時候還看得見 -->
      <div v-if="answering" class="answering">
        <span class="answering-label">正在回應</span>
        <span class="answering-text">{{ answering }}</span>
        <button class="answering-drop" title="不聊這個了" @click="dropAnswering">✕</button>
      </div>
      <div v-if="photo" class="photo-preview">
        <img :src="photo.url" alt="" @error="onPhotoUnreadable" />
        <button class="photo-remove" title="不附這張了" @click="dropPhoto">✕</button>
      </div>
      <textarea
        ref="textareaRef"
        v-model="input"
        class="composer-input"
        rows="2"
        placeholder="想說什麼都可以，樹在聽……"
        @keydown="onKeydown"
      ></textarea>
      <div class="composer-actions">
        <button class="photo-btn" title="附一張照片" @click="fileInputRef?.click()">📷</button>
        <input
          ref="fileInputRef"
          type="file"
          accept="image/*"
          hidden
          @change="onPhotoChange"
        />
        <button class="send-btn" @click="send">丟給樹</button>
      </div>
    </div>
    <!-- 入夜後把動線縫起來：寫字的地方在下面，收工的按鈕在右上角 -->
    <div v-if="isCollecting" class="composer-hint">
      {{
        evening && hasWords
          ? '說得差不多了的話，右上角可以種下今天的樹 🌱'
          : '沒有字數要求，寫一句話也可以，什麼都不寫也沒關係。'
      }}
    </div>

    <!-- 錯誤（療癒文案） -->
    <div v-if="error" class="error-toast" @click="error = null">{{ error }}</div>

    <!-- 種樹全螢幕畫面 -->
    <div v-if="overlay !== 'none'" class="grow-overlay">
      <!-- 最後一句話陪著等待；日記出來後淡出——話被樹收進日記裡了 -->
      <div v-if="lastWords" class="grow-msg" :class="{ absorbed: overlay === 'done' }">
        {{ lastWords }}
      </div>

      <div class="grow-tree" :class="{ quiet: reduceMotion }">
        <div class="glow"></div>
        <div class="g-trunk"></div>
        <div class="g-c1"></div>
        <div class="g-c2"></div>
        <div class="g-c3"></div>
        <div class="spark s1"></div>
        <div class="spark s2"></div>
        <div class="spark s3"></div>
      </div>

      <div v-if="overlay === 'growing'" class="grow-wait">
        <div class="grow-wait-title">樹正在慢慢長大……</div>
        <div class="grow-wait-sub">深呼吸一下，等待也是今天的一部分。</div>
      </div>

      <template v-if="overlay === 'done'">
        <div class="grow-diary">
          <div class="grow-diary-head">
            <EmotionTree :emotion="day.emotion" :width="28" />
            <span v-if="emotionMeta">{{ emotionMeta.label }}</span>
          </div>
          <div class="grow-diary-text">{{ day.diary }}</div>
        </div>
        <div class="grow-reply-row">
          <div class="tree-avatar"></div>
          <div class="grow-reply">
            <TypeWriter :text="day.tree_reply ?? ''" @done="replyTyped = true" />
          </div>
        </div>
      </template>

      <div class="grow-spacer"></div>

      <div v-if="overlay === 'done'" class="grow-footer" :class="{ ready: replyTyped }">
        <button class="grow-pill" @click="closeOverlay">
          這棵樹種好了，今天先到這裡 🌙
        </button>
      </div>
    </div>
  </div>

  <!-- 後端還沒起來、連不上：不留一整頁空白 -->
  <div v-else-if="loadError" class="page">
    <div class="load-error">
      {{ loadError }}
      <button class="q-btn primary" @click="load">再試一次</button>
    </div>
  </div>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  min-height: 100%;
  padding: 56px 64px;
  max-width: 1035px;
}

.header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 36px;
}

.date {
  font: 400 18px var(--sans);
  color: var(--ink-mute);
}

.greeting {
  font: 600 33px var(--serif);
  color: var(--ink);
  margin-top: 4px;
}

.header-right {
  display: flex;
  align-items: flex-end;
  gap: 18px;
}

.plant-btn {
  border: 1px solid var(--accent);
  color: var(--accent);
  padding: 10px 22px;
  border-radius: 20px;
  font: 600 18px var(--sans);
  transition: all 0.3s ease;
}

.plant-btn:hover {
  background: var(--accent);
  color: var(--accent-contrast);
}

/* 還沒有話丟給樹：按鈕還在睡。看得到（知道儀式在哪裡），但明顯不是時候 */
.plant-btn.dormant {
  opacity: 0.35;
  pointer-events: none;
}

/* 入夜且說過話了：燈亮起來，可以收工了 */
.plant-btn.lit {
  background: var(--accent);
  color: var(--accent-contrast);
}

/* 今日問題 */
.question-card {
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: 18px;
  padding: 18px 22px;
  margin-bottom: 28px;
  max-width: 810px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.question-text {
  font: 500 19px/1.7 var(--sans);
  color: var(--ink);
}

.question-actions {
  display: flex;
  gap: 10px;
}

.q-btn {
  font: 500 17px var(--sans);
  color: var(--ink-soft);
  background: var(--bg-app);
  border: 1px solid var(--border);
  padding: 6px 14px;
  border-radius: 14px;
  transition: all 0.25s ease;
}

.q-btn:hover {
  color: var(--accent);
  border-color: var(--accent);
}

/* 「說話」跟「算了」不該長得一樣重——一個很累的人要能一眼看到說話在哪 */
.q-btn.primary {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--accent-contrast);
}

.q-btn.primary:hover {
  background: var(--accent-deep);
  border-color: var(--accent-deep);
  color: var(--accent-contrast);
}

.q-btn.quiet {
  background: none;
  border-color: transparent;
  color: var(--ink-mute);
}

.q-btn.quiet:hover {
  color: var(--ink-soft);
  border-color: transparent;
}

/* 補種邀請：一行安靜的字，壓成 mute 色不用全域的 accent 連結色——
   它是邀請不是紅點，hover 時才透出可以點的暖色 */
.backfill-invite {
  align-self: flex-start;
  font: 400 17px var(--sans);
  color: var(--ink-mute);
  margin: 0 2px 26px;
  transition: color 0.25s ease;
}

.backfill-invite:hover {
  color: var(--accent);
}

/* 聊天 */
.chat {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-width: 810px;
}

.bubble-row {
  align-self: flex-end;
  display: flex;
  align-items: center;
  gap: 8px;
  max-width: 80%;
  margin-top: 10px;
}

.bubble {
  background: var(--bg-bubble-user);
  color: var(--ink-strong);
  padding: 14px 18px;
  border-radius: 18px 18px 4px 18px;
  font: 400 19px/1.6 var(--sans);
  animation: ts-fade-in 0.4s ease;
  /* 換行照說的時候的樣子；很長的網址也要折，不撐破版面 */
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.bubble-photo {
  display: block;
  max-width: 240px;
  border-radius: 12px;
  margin-bottom: 6px;
}

/* 改字與收回：平時淡淡的、不搶話，但看得見——完全隱形的話，
   打錯字的人只會以為說出去就改不了了 */
.msg-action {
  opacity: 0.35;
  color: var(--ink-faint);
  font-size: 15px;
  transition:
    opacity 0.25s ease,
    color 0.25s ease;
}

.bubble-row:hover .msg-action {
  opacity: 1;
}

.msg-action:focus-visible,
.msg-action.asking {
  opacity: 1;
}

.msg-action.asking {
  color: var(--accent);
}

.msg-action:hover {
  color: var(--ink-soft);
}

/* 編輯時整列撐到允許的最大寬度（仍受 .bubble-row 的 80% 上限）：
   textarea 的預設寬度比原泡泡窄，不撐開的話一進編輯文字就重新折行 */
.bubble-row.row-editing {
  width: 100%;
}

.bubble.editing {
  flex: 1;
  animation: none;
  box-shadow: 0 0 0 2px var(--accent) inset;
}

.edit-input {
  display: block;
  width: 100%;
  border: none;
  background: transparent;
  padding: 0;
  resize: none;
  overflow: hidden;
  color: inherit;
  font: inherit;
}

.edit-input:focus {
  outline: none;
}

.edit-hint {
  margin-top: 6px;
  font: 400 13px var(--sans);
  color: var(--ink-mute);
}

.bubble-meta {
  align-self: flex-end;
  font: 400 15px var(--sans);
  color: var(--ink-mute);
  margin: 2px 4px 0 0;
}

/* 一句話都還沒說的時候不要撐開：問題在上、輸入框在遠遠的下面，
   中間那片空白讀起來是「這裡沒有人」，正好跟這個 App 想給的相反。
   有了第一則訊息，空白才變成等待下一句的呼吸空間，這時才沉底 */
.chat-spacer {
  min-height: 32px;
}

.chat-spacer.grow {
  flex: 1;
}

/* 輸入區 */
.composer {
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: 22px;
  padding: 22px 24px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  max-width: 810px;
  transition:
    border-color 0.5s ease,
    box-shadow 0.5s ease;
}

/* 游標在寫字的地方，框就跟著醒過來——很淡，是「我在聽」不是「請填寫」 */
.composer:focus-within {
  border-color: oklch(80% 0.06 55);
}

/* 「聊聊這個」按下後的微光，1.6 秒後自己退掉 */
.composer.nudge {
  border-color: var(--accent);
  box-shadow: 0 0 0 5px oklch(66% 0.12 45 / 0.14);
}

/* 正在回應的問題：淡引用，不是待填欄位——所以沒有底色、沒有邊框、隨手可拿掉 */
.answering {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding-left: 10px;
  border-left: 2px solid var(--border-soft);
  color: var(--ink-mute);
}

.answering-label {
  flex: none;
  font: 400 15px/1.6 var(--sans);
  color: var(--ink-faint);
}

.answering-text {
  flex: 1;
  font: 400 17px/1.5 var(--serif);
  color: var(--ink-soft);
}

.answering-drop {
  flex: none;
  font-size: 14px;
  color: var(--ink-faint);
  opacity: 0.7;
  transition: opacity 0.25s ease;
}

.answering-drop:hover {
  opacity: 1;
}

.composer-input {
  border: none;
  outline: none;
  resize: none;
  background: transparent;
  padding: 0;
  font: 400 20px/1.6 var(--sans);
  color: var(--ink);
  /* 兩行是起點不是天花板：空框的呼吸感留著，高度交給 autosizeComposer。
     max-height 要跟 COMPOSER_MAX_HEIGHT 同一個數字 */
  min-height: 64px;
  max-height: 320px;
  overflow-y: hidden;
  /* 真的寫滿才出現的那條，也要是暖的——原生捲軸在這一頁像另一個世界 */
  scrollbar-width: thin;
  scrollbar-color: var(--ink-faint) transparent;
}

/* 舊版 WebKit 不吃上面的標準屬性，那條帶箭頭的原生捲軸會照樣冒出來 */
.composer-input::-webkit-scrollbar {
  width: 6px;
}

.composer-input::-webkit-scrollbar-thumb {
  background: var(--ink-faint);
  border-radius: 3px;
}

.composer-input::-webkit-scrollbar-track {
  background: transparent;
}

.composer.quiet {
  transition: none;
}

.composer-input::placeholder {
  color: var(--ink-mute);
}

.composer-actions {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: 12px;
}

.photo-btn {
  font-size: 23px;
  opacity: 0.6;
  transition: opacity 0.25s ease;
}

.photo-btn:hover {
  opacity: 1;
}

.photo-preview {
  position: relative;
  align-self: flex-start;
}

.photo-preview img {
  max-height: 96px;
  border-radius: 12px;
  display: block;
}

.photo-remove {
  position: absolute;
  top: -8px;
  right: -8px;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: var(--ink-soft);
  color: var(--bg-card);
  font-size: 14px;
}

.send-btn {
  background: var(--accent);
  color: var(--accent-contrast);
  padding: 10px 22px;
  border-radius: 20px;
  font: 600 18px var(--sans);
  transition: background 0.25s ease;
}

.send-btn:hover {
  background: var(--accent-deep);
}

.composer-hint {
  font: 400 17px var(--sans);
  color: var(--ink-mute);
  margin-top: 16px;
}

/* 已種下（唯讀） */
.diary-area {
  display: flex;
  flex-direction: column;
  gap: 22px;
  max-width: 810px;
}

.diary-card {
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: 22px;
  padding: 28px 32px;
  animation: ts-fade-in 0.5s ease;
}

.diary-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 16px;
}

.emotion-label {
  font: 500 17px var(--sans);
  color: var(--ink-soft);
}

.diary-text {
  font: 400 20px/2 var(--sans);
  color: var(--ink);
  white-space: pre-wrap;
  text-wrap: pretty;
}

.reply-row {
  display: flex;
  gap: 14px;
  align-items: flex-start;
}

.tree-avatar {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  background: oklch(78% 0.1 35);
  flex-shrink: 0;
  margin-top: 2px;
}

.reply-bubble {
  background: var(--bg-bubble-tree);
  color: var(--ink);
  padding: 16px 20px;
  border-radius: 4px 18px 18px 18px;
  font: 400 20px/1.8 var(--sans);
}

.tomorrow {
  margin-top: 6px;
  font: 400 17px var(--sans);
  color: var(--ink-mute);
}

/* 種樹全螢幕 */
.grow-overlay {
  position: fixed;
  inset: 0;
  z-index: 40;
  background: linear-gradient(160deg, oklch(48% 0.08 55), oklch(28% 0.06 25));
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 64px 80px;
  overflow-y: auto;
  animation: ts-fade-in 0.6s ease;
}

.grow-msg {
  align-self: flex-end;
  background: oklch(94% 0.02 78 / 0.9);
  color: var(--ink);
  padding: 14px 18px;
  border-radius: 18px 18px 4px 18px;
  font: 400 19px/1.6 var(--sans);
  max-width: 585px;
  transition: opacity 0.8s ease;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  /* 說得再長也只露前幾行：全放出來的話，樹和收工的按鈕會被推到畫面外 */
  flex-shrink: 0;
  max-height: calc(4lh + 28px);
  overflow: hidden;
}

/* 保留佔位，樹不會往上跳 */
.grow-msg.absorbed {
  opacity: 0;
}

.grow-tree {
  position: relative;
  width: 280px;
  height: 220px;
  margin-top: 32px;
  flex-shrink: 0;
}

.glow {
  position: absolute;
  left: 50%;
  top: 20px;
  /* 光暈和 .g-c1 置中用 translate 個別屬性：ts-breathe 動的是 transform，
     寫在 transform 裡會被整個蓋掉，樹冠和光暈就一直偏右、沒對準樹幹 */
  translate: -50% 0;
  width: 200px;
  height: 200px;
  border-radius: 50%;
  background: radial-gradient(circle, oklch(85% 0.09 45 / 0.5), transparent 70%);
  filter: blur(6px);
  animation: ts-breathe 5s ease-in-out infinite;
}

.g-trunk {
  position: absolute;
  bottom: 0;
  left: 50%;
  transform: translateX(-50%);
  width: 16px;
  height: 70px;
  background: var(--trunk);
  border-radius: 6px;
}

.g-c1 {
  position: absolute;
  bottom: 56px;
  left: 50%;
  translate: -50% 0;
  width: 110px;
  height: 110px;
  border-radius: 50%;
  background: oklch(78% 0.1 35);
  animation: ts-breathe 5s ease-in-out infinite;
}

.g-c2 {
  position: absolute;
  bottom: 78px;
  left: 28%;
  width: 76px;
  height: 76px;
  border-radius: 50%;
  background: oklch(85% 0.08 35);
  animation: ts-breathe 5s ease-in-out infinite 0.3s;
}

.g-c3 {
  position: absolute;
  bottom: 86px;
  left: 56%;
  width: 64px;
  height: 64px;
  border-radius: 50%;
  background: oklch(70% 0.12 35);
  animation: ts-breathe 5s ease-in-out infinite 0.6s;
}

.spark {
  position: absolute;
  border-radius: 50%;
  background: oklch(92% 0.05 80);
}

.s1 {
  bottom: 120px;
  left: 30%;
  width: 6px;
  height: 6px;
  animation: ts-rise 3s ease-in infinite;
}

.s2 {
  bottom: 130px;
  left: 60%;
  width: 5px;
  height: 5px;
  animation: ts-rise 3.4s ease-in infinite 0.8s;
}

.s3 {
  bottom: 110px;
  left: 48%;
  width: 5px;
  height: 5px;
  animation: ts-rise 3.8s ease-in infinite 1.6s;
}

/* 畫面安靜時不呼吸、火花不飄 */
.grow-tree.quiet * {
  animation: none;
}

/* 火花不飄就收起來：停在起點、不透明，看起來只是三個卡在半空的點 */
.grow-tree.quiet .spark {
  display: none;
}

.grow-wait {
  margin-top: 28px;
  text-align: center;
}

.grow-wait-title {
  font: 600 25px var(--serif);
  color: oklch(96% 0.015 80);
}

.grow-wait-sub {
  margin-top: 8px;
  font: 400 18px var(--sans);
  color: oklch(90% 0.02 80 / 0.7);
}

.grow-diary {
  margin-top: 28px;
  background: oklch(98% 0.01 80 / 0.96);
  border-radius: 18px;
  padding: 22px 26px;
  max-width: 710px;
  width: 100%;
  animation: ts-fade-in 0.6s ease;
}

.grow-diary-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font: 500 17px var(--sans);
  color: var(--ink-soft);
  margin-bottom: 10px;
}

.grow-diary-text {
  font: 400 19px/1.9 var(--sans);
  color: var(--ink);
  white-space: pre-wrap;
}

.grow-reply-row {
  align-self: flex-start;
  display: flex;
  gap: 14px;
  margin-top: 24px;
  max-width: 710px;
}

.grow-reply {
  background: oklch(98% 0.01 80 / 0.96);
  color: var(--ink);
  padding: 16px 20px;
  border-radius: 4px 18px 18px 18px;
  font: 400 20px/1.8 var(--sans);
}

.grow-spacer {
  flex: 1;
  min-height: 30px;
}

.grow-footer {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  opacity: 0;
  transition: opacity 0.8s ease;
}

.grow-footer.ready {
  opacity: 1;
}

.grow-pill {
  background: oklch(97% 0.015 80 / 0.15);
  border: 1px solid oklch(97% 0.015 80 / 0.35);
  color: oklch(97% 0.015 80);
  padding: 12px 28px;
  border-radius: 20px;
  font: 600 18px var(--sans);
  transition: background 0.3s ease;
}

.grow-pill:hover {
  background: oklch(97% 0.015 80 / 0.28);
}

.load-error {
  display: flex;
  align-items: center;
  gap: 18px;
  font: 400 19px var(--sans);
  color: var(--ink-mute);
}
</style>
