// 初始化 Vue 应用和可刷新的任务哈希路由。
import { createApp, h } from 'vue'
import { createRouter, createWebHashHistory, RouterView } from 'vue-router'
import Desk from './features/tasks/Desk.vue'
import './style.css'
const router=createRouter({history:createWebHashHistory(),routes:[{path:'/tasks',name:'center',component:Desk},{path:'/:id?',component:Desk}]})
createApp({render:()=>h(RouterView)}).use(router).mount('#app')
