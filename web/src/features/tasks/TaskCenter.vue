<!-- 任务中心展示同一数据库快照的容量、排队位置和历史记录。 -->
<script setup lang="ts">
import {onUnmounted,ref} from 'vue'
import {api,type Page} from '../../api'
import {describe} from './progress'

const data=ref<Page>(),page=ref(1),error=ref(''),loading=ref(false)
const size=10
/** 等待当前请求完成再刷新，翻页失败时保留上一页。 */
async function refresh(target=page.value){
  if(loading.value)return
  loading.value=true
  try{
    data.value=await api<Page>('/tasks?page='+target+'&size='+size)
    page.value=target
    error.value=''
  }catch(e){
    error.value=e instanceof Error?e.message:'加载失败'
  }finally{loading.value=false}
}
void refresh()
const timer=setInterval(()=>void refresh(),5000)
onUnmounted(()=>clearInterval(timer))
</script>

<template>
<section class="panel">
  <p v-if="error" role="alert">{{error}}，稍后自动重试</p>
  <template v-if="data">
    <div class="top"><h2>执行中 {{data.running}}/{{data.capacity}}　·　排队 {{data.queued}}</h2>
      <span>每 5 秒刷新</span></div>
    <p v-if="!data.total">暂无任务，点击右上角新建任务。</p>
    <RouterLink v-for="item in data.items" :key="item.id" class="row" :to="'/'+item.id">
      <span>#{{item.id}}</span><div>{{item.title}}</div>
      <time :datetime="item.queuedAt">{{new Date(item.queuedAt).toLocaleString()}}</time>
      <span>{{describe(item.status)}}{{item.position?' · 第 '+item.position+' 位':''}}</span>
    </RouterLink>
    <div v-if="data.total>size" class="actions">
      <button class="light" :disabled="loading||page===1" @click="refresh(page-1)">上一页</button>
      {{page}} / {{Math.ceil(data.total/size)}}
      <button class="light" :disabled="loading||page*size>=data.total" @click="refresh(page+1)">下一页</button>
    </div>
  </template>
  <p v-else-if="!error">正在读取任务…</p>
</section>
</template>

<style scoped>
.row{display:grid;grid-template-columns:6em 1fr 13em 11em;gap:10px;align-items:center;padding:16px 0;border-top:1px solid var(--line);overflow-wrap:anywhere}
.row:hover{background:#f4f9f8}
.row div{color:#192e35;font-weight:600}
.row span:last-child{text-align:right}
time,.top span{font-size:13px;color:#5e717b}
@media(max-width:760px){.row{grid-template-columns:auto 1fr}.row time{grid-column:1/-1}.row span:last-child{text-align:left;grid-column:1/-1}}
</style>
