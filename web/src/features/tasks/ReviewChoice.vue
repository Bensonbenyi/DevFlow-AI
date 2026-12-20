<!-- 仅展示部署端允许的固定审查流程，未选择时保持单 Agent。 -->
<script setup lang="ts">
import {computed,watch} from 'vue'
const props=defineProps<{reviewers:string[],scope:string}>()
const choice=defineModel<string>({required:true})
// 外部 CLI 仅通过了单文件范围的验证。
const available=computed(()=>props.reviewers.filter(agent=>agent==='builtin'||(agent==='codex'&&props.scope==='file')))
// 权限或范围收紧后不再提交不可用的审查者。
watch(available,list=>{if(!list.includes(choice.value))choice.value=''})
</script>
<template>
<label v-if="available.length">独立审查
<select v-model="choice">
<option value="">不启用</option>
<option v-for="agent in available" :key="agent" :value="agent">{{agent==='builtin'?'内置 · 独立会话':'Codex CLI'}}</option>
</select>
</label>
<p v-if="choice" class="notice">实现 → 只读审查 → 人工验收。审查者只接收验收条件与候选补丁，共用任务预算。</p>
</template>
