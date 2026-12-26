import { defineStore } from 'pinia'
import { ref } from 'vue'

import { api } from '@/api'
import { effectiveDateOf } from '@/format'
import type { TodayResponse } from '@/types'

export const useTodayStore = defineStore('today', () => {
  const today = ref<TodayResponse | null>(null)
  const planting = ref(false)

  async function load() {
    today.value = await api.getToday()
  }

  async function send(content: string, photo?: File) {
    const msg = await api.sendMessage(content, photo)
    // 頁面開著跨過凌晨四點：這句話已經是新的一天的，不能接在昨天的後面
    if (today.value?.date === effectiveDateOf(new Date(msg.created_at))) {
      today.value.messages.push(msg)
    } else {
      await load()
    }
  }

  async function edit(id: number, content: string) {
    const msg = await api.updateMessage(id, content)
    if (today.value) {
      today.value.messages = today.value.messages.map((m) => (m.id === id ? msg : m))
    }
  }

  async function remove(id: number) {
    await api.deleteMessage(id)
    if (today.value) {
      today.value.messages = today.value.messages.filter((m) => m.id !== id)
    }
  }

  // 種的是畫面上的那一天，不是「現在」的今天：剛過凌晨四點時兩者差一天
  async function plant() {
    if (planting.value || !today.value) return
    planting.value = true
    try {
      const day = await api.plantDay(today.value.date)
      if (today.value?.date === day.date) today.value = { ...today.value, ...day }
    } finally {
      planting.value = false
    }
  }

  return { today, planting, load, send, edit, remove, plant }
})
