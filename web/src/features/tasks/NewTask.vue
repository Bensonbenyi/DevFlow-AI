<!-- 选择任务范围并幂等提交。 -->
<script setup lang="ts">
import ReviewChoice from './ReviewChoice.vue'
import {ref,watch} from 'vue'
import {useRouter} from 'vue-router'
import {createTask} from '../../api/tasks'
const router=useRouter(), busy=ref(false), error=ref('')
/** 保留输入并显示提交失败原因。 */
const fail=(e:unknown)=>error.value=e instanceof Error?e.message:'连接失败'
let last='', requestId=''
import {computed} from 'vue'
import type {Options} from '../../api'
const {options}=defineProps<{options:Options}>()
const agent=ref('builtin'),reviewAgent=ref('')
const available=computed(()=>agent.value==='builtin'?options.configured:options.codex)
const selection=ref(0)
const repo=computed(()=>options.repositories[selection.value])
const title=ref("修复空白用户名的问候语")
const scope=ref<'file'|'directory'>('file')
// 切换仓库时恢复最小范围，避免沿用上一个仓库的选择。
watch(selection,()=>scope.value='file')
const file=ref('Greeting.java'), description=ref('为空白用户名返回访客问候，保留方法签名')
const titleLength=computed(()=>Array.from(title.value.trim()).length)
// 提交入口与按钮共用校验，按 Unicode 码点计数，避免误判表情字符。
const validTitle=computed(()=>titleLength.value>=1 && titleLength.value<=80)
const criteria=ref('null、空串和纯空格返回 Hello, guest!，Alice 返回 Hello, Alice!')
/** 重试相同输入时复用请求号，提交成功后才清除。 */
async function submit(){
  if(!repo.value||busy.value||!available.value||!validTitle.value)return
  const {repoId,branch}=repo.value
  const form={...(reviewAgent.value?{reviewAgent:reviewAgent.value}:{}),agent:agent.value,title:title.value.trim(),repoId,branch,...(scope.value==='directory'?{scope:'directory'}:{file:file.value}),description:description.value,acceptanceCriteria:criteria.value}
  if(last!==JSON.stringify(form)){last=JSON.stringify(form);requestId=crypto.randomUUID()}
  busy.value=true;error.value=''
  try{
    const result=await createTask({...form,requestId})
    last=''
    await router.push('/'+result.id)
  }catch(e){fail(e)}finally{busy.value=false}
}
</script>
<template>
<p v-if="error" role="alert">{{ error }}</p>
<p v-if="!repo" class="notice">暂无可用仓库，请联系管理员授权后刷新页面。</p>
<div v-else class="grid">
<form class="panel" @submit.prevent="submit">
<h2>修改范围</h2>
<div class="pair"><label>代码仓库<select v-model="selection" :disabled="options.repositories.length===1"><option v-for="(r,i) in options.repositories" :key="r.repoId" :value="i">{{r.repoId}} · {{r.source}}</option></select></label>
<label>分支<input readonly :value="repo.branch"></label></div>
<label v-if="options.codex">Agent<select v-model="agent" @change="scope='file'"><option value="builtin">内置</option><option value="codex">Codex CLI</option></select></label>
<label>授权范围<select v-model="scope"><option value="file">单文件</option><option v-if="repo.directory && agent==='builtin'" value="directory">项目目录（多文件）</option></select></label>
<p v-if="scope==='directory'" class="notice">允许模型查看和编辑整个项目目录，并可新建文件。最多 128 个基准文件，共 2 MiB。</p>
<label v-else>文件路径<input required v-model="file" placeholder="src/Greeting.java"></label>
<ReviewChoice v-model="reviewAgent" :reviewers="options.reviewers??[]" :scope="scope"/>
<h2 class="divide">任务要求</h2>
<label>任务标题（{{titleLength}} / 80）<input required v-model="title" placeholder="简述本次修改"></label>
<label>修改说明<textarea required maxlength="4000" rows="3" v-model="description"></textarea></label>
<label>验收条件（最多 1,000 字）<textarea required maxlength="1000" rows="3" v-model="criteria"></textarea></label>
<p v-if="!validTitle" role="alert">标题去掉首尾空白后须为 1 到 80 字</p>
<div class="actions"><button :disabled="busy||!available||!validTitle">{{busy?'提交中…':'提交任务　→'}}</button></div>
</form>
<aside><section class="panel"><h2>执行配置</h2>
<dl v-if="agent==='codex'"><dt>Agent</dt><dd>Codex CLI 0.179.0</dd><dt>模型</dt><dd>gpt-5.4-mini</dd></dl>
<dl v-else><dt>Agent</dt><dd>{{options.agent}}</dd><dt>模型</dt><dd>{{options.model}}</dd><dt>思考模式</dt><dd class="green">● 已开启</dd></dl>
<p v-if="!available" class="notice">尚未配置模型密钥。请在项目根目录的 .env 填写 ZHIPU_API_KEY，然后重启服务。</p></section>
<section class="panel"><h2>提交前确认</h2><p>仅发送获准提供给模型的文件和任务要求。文件须为 UTF-8 文本，最大 32 KiB。</p><p>从分支最新提交提取文件，忽略未提交改动。生成的补丁需手动应用和验证。</p></section></aside>
</div>
</template>
