<!-- 工作台导航和共享登录状态。 -->
<script setup lang="ts">
import {ref} from 'vue'
import {useRoute,useRouter} from 'vue-router'
import {api,type Options} from '../../api'
import NewTask from './NewTask.vue'
import TaskDetail from './TaskDetail.vue'
import Members from '../team/Members.vue'
import Audits from '../team/Audits.vue'
import TaskCenter from './TaskCenter.vue'
const route=useRoute(), router=useRouter()
const options=ref<Options>(), lookup=ref(''), error=ref('')
// 将请求失败显示在当前页面，保留表单输入。
const fail=(e:unknown)=>error.value=e instanceof Error?e.message:'连接失败'
api<Options>('/options').then(o=>options.value=o).catch(fail)
/** 管理员手动启停，只有服务端确认后才更新选项。 */
async function toggleCodex(){
  if(!options.value?.admin)return
  error.value=''
  try{
    const result=await api<{enabled:boolean}>('/admin/agents/codex',{enabled:!options.value.codex},'PATCH')
    options.value.codex=result.enabled
    options.value=await api<Options>('/options')
  }catch(e){fail(e)}
}
/** 注销后销毁当前视图。 */
async function logout(){
  try{await api('/logout',{});window.dispatchEvent(new Event('signed-out'))}catch(e){fail(e)}
}
</script>
<template>
<header><nav><RouterLink to="/" class="brand"><b>⌘</b> DevFlow <i>AI</i></RouterLink>
<form @submit.prevent="router.push('/'+lookup)"><input aria-label="任务号" required pattern="[0-9]+" placeholder="输入任务号" v-model="lookup"><button class="light">打开</button></form>
<span class="identity">●　{{ options?.user }}</span><button class="light" @click="logout">退出</button></nav></header>
<main>
<div class="top"><div><small>WORKSPACE　/　代码任务</small><h1>{{route.name==='admin'?'团队管理':route.name==='center'?'任务中心':route.params.id?'任务 #'+route.params.id:'新建代码任务'}}</h1></div>
<div class="links"><RouterLink v-if="options?.admin" to="/admin">团队管理</RouterLink><RouterLink v-if="route.name!=='center'" to="/tasks">任务中心</RouterLink>
<RouterLink v-if="route.name==='admin' || route.params.id || route.name==='center'" to="/">＋ 新建任务</RouterLink></div></div>
<p v-if="error" role="alert">{{ error }}</p>
<template v-if="route.name==='admin'"><section v-if="options?.admin" class="panel">
<h2>外部 Agent</h2><p>Codex CLI 0.179.0 仅支持单文件。启用前需验证镜像并配置独立密钥，重启后关闭。</p>
<button class="light" @click="toggleCodex">{{options.codex?'禁用':'启用'}} Codex</button></section>
<Members v-if="options?.admin" :repos="options.repositories.map(r=>r.repoId)"/><Audits v-if="options?.admin"/></template>
<TaskCenter v-else-if="route.name==='center' && options" :admin="options.admin"/>
<NewTask v-else-if="!route.params.id && options" :options="options"/>
<TaskDetail :reviewers="options?.reviewers??[]" :codex="!!options?.codex" v-if="route.params.id && route.name!=='admin'"/>
</main>
</template>
