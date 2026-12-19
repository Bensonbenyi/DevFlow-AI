<!-- 管理员按任务、操作者和本地时间区间查询操作记录。 -->
<script setup lang="ts">
import {ref} from 'vue'
import {api} from '../../api'
type Audit={at:string,actor:string,action:string,result:string,taskId:string,sourceId:string,targetUser:string,reason:string}
const labels:Record<string,string>={CREATE:'提交',REDO:'重做',CANCEL:'取消',ACCEPT:'通过',REJECT:'驳回',DOWNLOAD:'下载',ADD_USER:'开户',ENABLE:'恢复',DISABLE:'停用',DENIED:'越权拒绝',TIMEOUT:'超时',INTERRUPTED:'中断'}
const items=ref<Audit[]>([]),actor=ref(''),taskId=ref(''),from=ref(''),to=ref(''),error=ref(''),page=ref(1)
/** 浏览器本地时间转成 UTC，保证不同地区的查询边界一致。 */
async function search(target=1){
  const params=new URLSearchParams({actor:actor.value.trim(),page:String(target)})
  if(taskId.value)params.set('taskId',taskId.value)
  if(from.value)params.set('from',new Date(from.value).toISOString())
  if(to.value)params.set('to',new Date(to.value).toISOString())
  try{items.value=await api<Audit[]>('/admin/audits?'+params);error.value='';page.value=target}
  catch(e){error.value=(e as Error).message}
}
void search()
</script>
<template>
<section class="panel">
<h2>操作审计</h2>
<form @submit.prevent="search()">
<div class="pair"><label>任务号<input pattern="[0-9]+" v-model="taskId"></label><label>操作者<input v-model="actor"></label></div>
<div class="pair"><label>开始时间<input type="datetime-local" v-model="from"></label><label>结束时间<input type="datetime-local" v-model="to"></label></div>
<div class="actions"><button>查询审计</button></div>
</form>
<p v-if="error" role="alert">{{error}}</p>
<p v-else-if="!items.length">没有匹配记录</p>
<div class="entry" v-for="(row,i) in items" :key="i">
<time>{{new Date(row.at).toLocaleString()}}</time>
{{row.actor}} · {{labels[row.action]||row.action}} {{row.targetUser}}
<RouterLink v-if="row.sourceId" :to="'/'+row.sourceId"> #{{row.sourceId}} → </RouterLink>
<RouterLink v-if="row.taskId" :to="'/'+row.taskId"> #{{row.taskId}}</RouterLink>
</div>
<div class="actions"><button class="light" :disabled="page===1" @click="search(page-1)">上一页</button>
<button class="light" :disabled="items.length<50" @click="search(page+1)">下一页</button></div>
</section>
</template>
