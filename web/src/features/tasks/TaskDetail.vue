<!-- 订阅任务、验收补丁和复制重做。 -->
<script setup lang="ts">
import ReviewChoice from './ReviewChoice.vue'
import {ref,watch} from 'vue'
import {useRouter} from 'vue-router'
import {createTask} from '../../api/tasks'
const router=useRouter(), busy=ref(false), error=ref('')
/** 保留输入并显示提交失败原因。 */
const fail=(e:unknown)=>error.value=e instanceof Error?e.message:'连接失败'
let last='', requestId=''
import {useRoute} from 'vue-router'
import {AccessDenied,api,base,type Task,type Preview} from '../../api'
import {getTask,getPreview} from '../../api/tasks'
import {describe,progressText,verificationText} from './progress'
import FileDiff from './FileDiff.vue'
import {useTaskEvents} from './useTaskEvents'
const route=useRoute()
const task=ref<Task>(), diff=ref<Preview>(), comment=ref('')
const {entries,connect,close,reconnecting}=useTaskEvents()
/** 按路由加载详情，忽略切换任务后迟到的响应。 */
async function load(id:string,listen=true){
  try{
    const result=await getTask(id)
    if(route.params.id!==id || (task.value && task.value.version>result.version))return
    task.value=result
    if(result.expiredAt)diff.value=undefined
    if(listen)connect(id,()=>{if(['QUEUED','RUNNING','STOPPING'].includes(task.value?.status??''))void load(id,false)})
    if(!diff.value && result.actions.includes('download')){
      const patch=await getPreview(id)
      if(route.params.id===id && task.value?.id===id)diff.value=patch
    }
  }catch(e){
    if(route.params.id!==id)return
    if(e instanceof AccessDenied)onTaskChange(undefined)
    fail(e)
  }
}
/** 切换任务时释放旧订阅，清空上一个任务的补丁、意见和错误。 */
function onTaskChange(id:string|string[]|undefined){
  redoOpen.value=false;close();error.value='';task.value=undefined;diff.value=undefined;comment.value=''
  if(id && typeof id==='string'){
    if(/^\d+$/.test(id))void load(id)
    else error.value='请输入数字任务号'
  }
}
// 服务端可能因撤权关闭连接，重连期间重新核验当前页面。
watch(reconnecting,active=>{
  if(active && task.value)void load(task.value.id,false)
})
// 运行和停止事件到达时立即刷新详情，完成事件仍由流结束回调处理。
watch(()=>entries.value.at(-1),event=>{
  if(task.value && ['QUEUED','RUNNING'].includes(task.value.status) && event?.type==='status' && /^(RUNNING|STOPPING)/.test(event.message))void load(event.taskId,false)
})
// 待验收时事件流已结束，定时同步其他页面的操作，离开任务即回收定时器。
watch(()=>task.value?.status==='PENDING_REVIEW'?task.value.id:undefined,(id,_,cleanup)=>{
  if(!id)return
  const timer=setInterval(()=>void load(id,false),5000)
  cleanup(()=>clearInterval(timer))
})

const props=defineProps<{codex:boolean,reviewers:string[]}>()
const redoReviewer=ref('')
const redoAgent=ref('builtin')
const redoOpen=ref(false),redoDescription=ref(''),redoCriteria=ref('')
watch(()=>route.params.id,onTaskChange,{immediate:true})
/** 复制输入字段，保留基准和授权范围，不复制模型会话。 */
function prepareRedo(original:Task){
  redoReviewer.value=''
  redoAgent.value=props.codex?original.input.agent:'builtin'
  redoDescription.value=original.input.description
  redoCriteria.value=original.input.acceptanceCriteria
  redoOpen.value=true
}
/** 同一份重做表单遇到网络异常时沿用本次新请求号。 */
async function redo(original:Task){
  if(busy.value)return
  const form={...original.input,reviewAgent:redoReviewer.value||undefined,agent:redoAgent.value,sourceTaskId:original.id,description:redoDescription.value,acceptanceCriteria:redoCriteria.value}
  if(last!==JSON.stringify(form)){last=JSON.stringify(form);requestId=crypto.randomUUID()}
  busy.value=true;error.value=''
  try{
    const result=await createTask({...form,requestId})
    last=''
    await router.push('/'+result.id)
  }catch(e){fail(e)}finally{busy.value=false}
}
/** 停止后继续订阅直到服务端完成回收。 */
async function cancelTask(id:string){
  busy.value=true
  try{await api('/tasks/'+id+'/cancel',{});await load(id,false)}
  catch(e){fail(e)}finally{busy.value=false}
}
/** 提交一次验收决定并重新加载完整历史。 */
async function review(decision:string){
  const id=task.value?.id
  if(!id)return
  busy.value=true;error.value=''
  try{
    await api('/tasks/'+id+'/review',{decision,comment:comment.value})
    await load(id)
  }catch(e){fail(e);await load(id,false)}finally{busy.value=false}
}
</script>
<template>
<p v-if="error" role="alert">{{ error }}</p>
<template v-if="task">
<section class="panel"><strong>{{describe(task.status)}}{{task.reason && task.reason!==task.status ? " · "+describe(task.reason) : ""}}</strong>
<button v-if="task.actions.includes('cancel')" :disabled="busy" @click="cancelTask(task.id)">取消任务</button>
<p v-if="task.input.sourceTaskId"><RouterLink :to="'/'+task.input.sourceTaskId">来源任务 #{{task.input.sourceTaskId}}</RouterLink></p>
<h2>{{task.input.title}}</h2><p>{{task.input.description}}</p><p>{{task.input.acceptanceCriteria}}</p>
<code>{{task.input.agent}} · {{task.source}} · {{task.input.repoId}} / {{task.input.branch}} / {{task.input.scope==='directory'?'项目目录':task.input.file}}<br>{{task.sha}}</code>
<p v-if="task.expiredAt" class="notice">日志和补丁已过期，不能下载或复制重做。验收记录仍可查看。</p>
<p v-if="task.reviewer">验收人 {{task.reviewer}} · {{new Date(task.reviewedAt).toLocaleString()}}</p>
<p v-if="task.comment">验收意见　{{task.comment}}</p></section>
<section class="panel" v-if="task.actions.includes('redo')">
<button v-if="!redoOpen" @click="prepareRedo(task)">复制重做</button>
<form v-else @submit.prevent="redo(task)">
<h2>沿用原提交重做</h2><p>从上方 SHA 重新开始，保留原任务和补丁。不会带入原对话。</p>
<label v-if="props.codex && task.input.scope==='file'">重做 Agent<select v-model="redoAgent"><option value="builtin">内置</option><option value="codex">Codex CLI</option></select></label>
<p v-else>重做 Agent　内置</p>
<ReviewChoice v-model="redoReviewer" :reviewers="props.reviewers" :scope="task.input.scope"/>
<label>修改说明<textarea required maxlength="4000" rows="4" v-model="redoDescription"></textarea></label>
<label>验收条件<textarea required maxlength="1000" rows="3" v-model="redoCriteria"></textarea></label>
<div class="actions"><button type="button" class="light" @click="redoOpen=false">收起</button><button :disabled="busy">提交重做</button></div>
</form></section>
<section class="panel"><h2>执行记录 {{reconnecting?'· 正在重连':''}}</h2>
<div v-for="e in entries" :key="e.seq" class="entry"><time>{{new Date(e.at).toLocaleTimeString()}}</time>{{progressText(e)}}</div></section>
<section v-if="diff?.agentReview" class="panel">
<h2>独立审查 · {{describe(diff.agentReview.status)}}</h2>
<p :class="{notice:diff.agentReview.status!=='CLEAR'}">{{diff.agentReview.note}}</p>
<p v-for="(usage,index) in [diff.agentReview.implementation,diff.agentReview.review]" :key="index">
{{index?'审查':'实现'}}　{{usage.version}} · {{usage.elapsedMs}} ms · {{usage.calls}} 次调用 · {{usage.tokens==null?'用量未知':usage.tokens+' tokens'}}
</p>
<code>补丁 SHA-256　{{diff.agentReview.digest}}</code>
<p>审查意见供人工验收参考。</p>
</section>
<section v-if="diff" class="panel"><div class="top"><h2>文件变更</h2><a :href="base+'/tasks/'+task.id+'/diff?download=true'">下载补丁 ↓</a></div>
<p class="notice">{{verificationText(diff.verification)}}</p>
<FileDiff :preview="diff"/>
<form v-if="task.actions.includes('review')" @submit.prevent="review('ACCEPT')"><label>验收意见（驳回必填）<textarea maxlength="1000" v-model="comment"></textarea></label>
<div class="actions"><button class="light" type="button" :disabled="busy||!comment.trim()" @click="review('REJECT')">驳回</button><button :disabled="busy">通过</button></div></form></section>
</template>
</template>
