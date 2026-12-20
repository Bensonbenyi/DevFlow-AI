<!-- 代码工作台，提供提交、事件回放、补丁下载与验收。 -->
<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {AccessDenied,api,base,type Task,type Preview,type Options} from '../../api'
import {describe,progressText} from './progress'
import FileDiff from './FileDiff.vue'
import Audits from './Audits.vue'
import Members from './Members.vue'
import TaskCenter from './TaskCenter.vue'
import {useTaskEvents} from './useTaskEvents'
const route=useRoute(), router=useRouter()
const options=ref<Options>(), selection=ref(0), lookup=ref(''), error=ref(''), busy=ref(false)
const repo=computed(()=>options.value?.repositories[selection.value])
const task=ref<Task>(), diff=ref<Preview>(), comment=ref('')
const title=ref("修复空白用户名的问候语")
const scope=ref<'file'|'directory'>('file')
// 切换仓库时恢复最小范围，避免沿用上一个仓库的选择。
watch(selection,()=>scope.value='file')
const file=ref('Greeting.java'), description=ref('为空白用户名返回访客问候，保留方法签名')
const titleLength=computed(()=>Array.from(title.value.trim()).length)
// 提交入口与按钮共用校验，按 Unicode 码点计数，避免误判表情字符。
const validTitle=computed(()=>titleLength.value>=1 && titleLength.value<=80)
const criteria=ref('null、空串和纯空格返回 Hello, guest!，Alice 返回 Hello, Alice!')
const {entries,connect,close,reconnecting}=useTaskEvents()
// 将请求失败显示在当前页面，保留表单输入。
const fail=(e:unknown)=>error.value=e instanceof Error?e.message:'连接失败'
api<Options>('/options').then(o=>options.value=o).catch(fail)
/** 注销后销毁当前视图。 */
async function logout(){
  try{await api('/logout',{});window.dispatchEvent(new Event('signed-out'))}catch(e){fail(e)}
}
let last='', requestId=''
/** 重试相同输入时复用请求号，提交成功后才清除。 */
async function submit(){
  if(!repo.value||busy.value||!options.value?.configured||!validTitle.value)return
  const {repoId,branch}=repo.value
  const form={title:title.value.trim(),repoId,branch,...(scope.value==='directory'?{scope:'directory'}:{file:file.value}),description:description.value,acceptanceCriteria:criteria.value}
  if(last!==JSON.stringify(form)){last=JSON.stringify(form);requestId=crypto.randomUUID()}
  busy.value=true;error.value=''
  try{
    const result=await api<Task>('/tasks',{...form,requestId})
    last=''
    await router.push('/'+result.id)
  }catch(e){fail(e)}finally{busy.value=false}
}
/** 按路由加载详情，忽略切换任务后迟到的响应。 */
async function load(id:string,listen=true){
  try{
    const result=await api<Task>('/tasks/'+id)
    if(route.params.id!==id || (task.value && task.value.version>result.version))return
    task.value=result
    if(result.expiredAt)diff.value=undefined
    if(listen)connect(id,()=>{if(['QUEUED','RUNNING','STOPPING'].includes(task.value?.status??''))void load(id,false)})
    if(!diff.value && result.actions.includes('download')){
      const patch=await api<Preview>('/tasks/'+id+'/diff?format=json')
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

const redoOpen=ref(false),redoDescription=ref(''),redoCriteria=ref('')
watch(()=>route.params.id,onTaskChange,{immediate:true})
/** 复制输入字段，保留基准和授权范围，不复制模型会话。 */
function prepareRedo(original:Task){
  redoDescription.value=original.input.description
  redoCriteria.value=original.input.acceptanceCriteria
  redoOpen.value=true
}
/** 同一份重做表单遇到网络异常时沿用本次新请求号。 */
async function redo(original:Task){
  if(busy.value)return
  const form={...original.input,sourceTaskId:original.id,description:redoDescription.value,acceptanceCriteria:redoCriteria.value}
  if(last!==JSON.stringify(form)){last=JSON.stringify(form);requestId=crypto.randomUUID()}
  busy.value=true;error.value=''
  try{
    const result=await api<Task>('/tasks',{...form,requestId})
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
<header><nav><RouterLink to="/" class="brand"><b>⌘</b> DevFlow <i>AI</i></RouterLink>
<form @submit.prevent="router.push('/'+lookup)"><input aria-label="任务号" required pattern="[0-9]+" placeholder="输入任务号" v-model="lookup"><button class="light">打开</button></form>
<span class="identity">●　{{ options?.user }}</span><button class="light" @click="logout">退出</button></nav></header>
<main>
<div class="top"><div><small>WORKSPACE　/　代码任务</small><h1>{{route.name==='admin'?'团队管理':route.name==='center'?'任务中心':route.params.id?'任务 #'+route.params.id:'新建代码任务'}}</h1></div>
<div class="links"><RouterLink v-if="options?.admin" to="/admin">团队管理</RouterLink><RouterLink v-if="route.name!=='center'" to="/tasks">任务中心</RouterLink>
<RouterLink v-if="route.name==='admin' || route.params.id || route.name==='center'" to="/">＋ 新建任务</RouterLink></div></div>
<p v-if="error" role="alert">{{ error }}</p>
<template v-if="route.name==='admin'"><Members v-if="options?.admin" :repos="options.repositories.map(r=>r.repoId)"/><Audits v-if="options?.admin"/></template>
<TaskCenter v-else-if="route.name==='center' && options" :admin="options.admin"/>
<p v-else-if="!route.params.id && options && !repo" class="notice">暂无可用仓库，请联系管理员授权后刷新页面。</p>
<div v-else-if="!route.params.id && options && repo" class="grid">
<form class="panel" @submit.prevent="submit">
<h2>修改范围</h2>
<div class="pair"><label>代码仓库<select v-model="selection" :disabled="options.repositories.length===1"><option v-for="(r,i) in options.repositories" :key="r.repoId" :value="i">{{r.repoId}} · {{r.source}}</option></select></label>
<label>分支<input readonly :value="repo.branch"></label></div>
<label>授权范围<select v-model="scope"><option value="file">单文件</option><option v-if="repo.directory" value="directory">项目目录（多文件）</option></select></label>
<p v-if="scope==='directory'" class="notice">允许模型查看和编辑整个项目目录，并可新建文件。最多 128 个基准文件，共 2 MiB。</p>
<label v-else>文件路径<input required v-model="file" placeholder="src/Greeting.java"></label>
<h2 class="divide">任务要求</h2>
<label>任务标题（{{titleLength}} / 80）<input required v-model="title" placeholder="简述本次修改"></label>
<label>修改说明<textarea required maxlength="4000" rows="3" v-model="description"></textarea></label>
<label>验收条件（最多 1,000 字）<textarea required maxlength="1000" rows="3" v-model="criteria"></textarea></label>
<p v-if="!validTitle" role="alert">标题去掉首尾空白后须为 1 到 80 字</p>
<div class="actions"><button :disabled="busy||!options.configured||!validTitle">{{busy?'提交中…':'提交任务　→'}}</button></div>
</form>
<aside><section class="panel"><h2>执行配置</h2>
<dl><dt>Agent</dt><dd>{{options.agent}}</dd><dt>模型</dt><dd>{{options.model}}</dd><dt>思考模式</dt><dd class="green">● 已开启</dd></dl>
<p v-if="!options.configured" class="notice">尚未配置模型密钥。请在项目根目录的 .env 填写 ZHIPU_API_KEY，然后重启服务。</p></section>
<section class="panel"><h2>提交前确认</h2><p>仅发送获准提供给模型的文件和任务要求。文件须为 UTF-8 文本，最大 32 KiB。</p><p>从分支最新提交提取文件，忽略未提交改动。生成的补丁需手动应用和验证。</p></section></aside>
</div>
<template v-if="task">
<section class="panel"><strong>{{describe(task.status)}}{{task.reason && task.reason!==task.status ? " · "+describe(task.reason) : ""}}</strong>
<button v-if="task.actions.includes('cancel')" :disabled="busy" @click="cancelTask(task.id)">取消任务</button>
<p v-if="task.input.sourceTaskId"><RouterLink :to="'/'+task.input.sourceTaskId">来源任务 #{{task.input.sourceTaskId}}</RouterLink></p>
<h2>{{task.input.title}}</h2><p>{{task.input.description}}</p><p>{{task.input.acceptanceCriteria}}</p>
<code>{{task.source}} · {{task.input.repoId}} / {{task.input.branch}} / {{task.input.scope==='directory'?'项目目录':task.input.file}}<br>{{task.sha}}</code>
<p v-if="task.expiredAt" class="notice">日志和补丁已过期，不能下载或复制重做。验收记录仍可查看。</p>
<p v-if="task.reviewer">验收人 {{task.reviewer}} · {{new Date(task.reviewedAt).toLocaleString()}}</p>
<p v-if="task.comment">验收意见　{{task.comment}}</p></section>
<section class="panel" v-if="task.actions.includes('redo')">
<button v-if="!redoOpen" @click="prepareRedo(task)">复制重做</button>
<form v-else @submit.prevent="redo(task)">
<h2>沿用原提交重做</h2><p>从上方 SHA 重新开始，保留原任务和补丁。不会带入原对话。</p>
<label>修改说明<textarea required maxlength="4000" rows="4" v-model="redoDescription"></textarea></label>
<label>验收条件<textarea required maxlength="1000" rows="3" v-model="redoCriteria"></textarea></label>
<div class="actions"><button type="button" class="light" @click="redoOpen=false">收起</button><button :disabled="busy">提交重做</button></div>
</form></section>
<section class="panel"><h2>执行记录 {{reconnecting?'· 正在重连':''}}</h2>
<div v-for="e in entries" :key="e.seq" class="entry"><time>{{new Date(e.at).toLocaleTimeString()}}</time>{{progressText(e)}}</div></section>
<section v-if="diff" class="panel"><div class="top"><h2>文件变更</h2><a :href="base+'/tasks/'+task.id+'/diff?download=true'">下载补丁 ↓</a></div>
<p class="notice">未自动运行测试，请在干净副本中验证补丁。</p>
<FileDiff :preview="diff"/>
<form v-if="task.actions.includes('review')" @submit.prevent="review('ACCEPT')"><label>验收意见（驳回必填）<textarea maxlength="1000" v-model="comment"></textarea></label>
<div class="actions"><button class="light" type="button" :disabled="busy||!comment.trim()" @click="review('REJECT')">驳回</button><button :disabled="busy">通过</button></div></form></section>
</template>
</main>
</template>
