// 初始化 Vue 应用和可刷新的任务哈希路由。
import { createApp } from 'vue'
import { createRouter, createWebHashHistory } from 'vue-router'
import SessionGate from './SessionGate.vue'
import Desk from './features/tasks/Desk.vue'
import './style.css'
const router=createRouter({history:createWebHashHistory(),routes:[{path:'/admin',name:'admin',component:Desk},{path:'/tasks',name:'center',component:Desk},{path:'/:id?',component:Desk}]})
createApp(SessionGate).use(router).mount('#app')
