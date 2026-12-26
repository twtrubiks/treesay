import { createRouter, createWebHistory } from 'vue-router'

// 一次全部載進來，不分頁面切開：整包才一百多 KB、又是本機，省不到什麼；切開的話，
// 更新重新打包後，還開著的舊分頁會找不到舊檔案，點選單就沒反應
import DayDetailView from '../views/DayDetailView.vue'
import ForestView from '../views/ForestView.vue'
import MemoryView from '../views/MemoryView.vue'
import ReportView from '../views/ReportView.vue'
import TodayView from '../views/TodayView.vue'
import UsageView from '../views/UsageView.vue'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      name: 'today',
      component: TodayView,
    },
    {
      path: '/forest',
      name: 'forest',
      component: ForestView,
    },
    {
      path: '/forest/:date',
      name: 'day-detail',
      component: DayDetailView,
    },
    {
      path: '/report',
      name: 'report',
      component: ReportView,
    },
    {
      path: '/memories',
      name: 'memories',
      component: MemoryView,
    },
    {
      path: '/usage',
      name: 'usage',
      component: UsageView,
    },
    // 沒對上的網址（打錯的、過期的書籤）安靜回首頁，不留空白畫面
    {
      path: '/:pathMatch(.*)*',
      redirect: { name: 'today' },
    },
  ],
})

export default router
