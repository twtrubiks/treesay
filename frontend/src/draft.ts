// 還沒送出的東西：打到一半的話、挑好的照片、改到一半的那則，還有正在回應的問題、
// 按過「先不想」的那一題。不放在首頁元件裡——切到別頁元件就整個拆掉。
// 字每改一次就記進這個瀏覽器的 localStorage：重新整理、不小心關掉分頁，都還在。
// 照片存不進 localStorage，只留在這次開著的頁面裡。

import { ref, shallowRef, watch, type Ref } from 'vue'

function kept(name: string): Ref<string> {
  const key = `treesay.draft.${name}`
  let saved = ''
  try {
    saved = localStorage.getItem(key) ?? ''
  } catch {
    // 讀不到就當沒有
  }
  const value = ref(saved)
  // sync：打完字馬上關掉分頁也要記得住，不等下一輪
  watch(
    value,
    (v) => {
      try {
        if (v) localStorage.setItem(key, v)
        else localStorage.removeItem(key)
      } catch {
        // 存不進去就只在這次開著的頁面有效
      }
    },
    { flush: 'sync' },
  )
  return value
}

export const input = kept('input')

// 正在改哪一則（訊息 id，空字串就是沒人在改）
export const editingId = kept('editing')
export const editText = kept('edit-text')

// 記的是哪一天的問題，不是「有沒有」：隔天換了一題就對不上，自己失效
export const answeringOn = kept('answering-on')
export const questionHiddenOn = kept('question-hidden-on')

export interface DraftPhoto {
  file: File
  url: string
}

export const photo = shallowRef<DraftPhoto | null>(null)

export function pickPhoto(file: File) {
  dropPhoto()
  photo.value = { file, url: URL.createObjectURL(file) }
}

export function dropPhoto() {
  if (photo.value) URL.revokeObjectURL(photo.value.url)
  photo.value = null
}
