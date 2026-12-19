<!-- 按 Git 文件头分组展示补丁，文件内容始终以转义后的纯文本呈现。 -->
<script setup lang="ts">
import {computed} from 'vue'
import type {Preview} from '../../api'
const props=defineProps<{preview:Preview}>()
const kinds={added:'新增',deleted:'删除',modified:'修改'}
// 只有 Git 文件头出现在行首，正文中同样的文本带有上下文或增删前缀。
const sections=computed(()=>props.preview.patch.split(/(?=^diff --git )/m))
</script>
<template>
<p>共 {{preview.files.length}} 个文件</p>
<details v-for="(part,index) in sections" :key="index" open>
<summary v-if="preview.files[index]">
  {{kinds[preview.files[index]!.kind]}}　{{preview.files[index]!.path}}
  <b class="green">+{{preview.files[index]!.added}}</b>　<b class="removed">−{{preview.files[index]!.deleted}}</b>
</summary>
<pre><span v-for="(line,i) in part.split('\n')" :key="i" :class="line.startsWith('+')?'plus':line.startsWith('-')?'minus':''">{{line}}<br></span></pre>
</details>
</template>
<style scoped>
summary{cursor:pointer;padding:12px 0;overflow-wrap:anywhere;font-weight:600}
details{border-top:1px solid #dce4e5}
b{margin-left:8px;font-variant-numeric:tabular-nums}
.removed{color:#ad3038}
</style>
