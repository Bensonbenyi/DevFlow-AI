<!-- 管理员创建成员、停用和恢复账号。 -->
<script setup lang="ts">
import {ref} from 'vue'
import {api} from '../../api'
defineProps<{repos:string[]}>()
const grants=ref<{user:string,repo:string}[]>([])
/** 判断服务端返回的当前仓库授权。 */
function allowed(user:string,repo:string){
  return grants.value.some(g=>g.user===user&&g.repo===repo)
}
/** 通过受 CSRF 保护的管理接口修改单个成员的仓库权限。 */
async function change(user:string,repo:string){
  try{
    await api('/admin/repositories/'+repo+'/members/'+user,{},allowed(user,repo)?'DELETE':'PUT')
    await update()
  }catch(e){error.value=(e as Error).message}
}
type Member={id:string,username:string,admin:boolean,enabled:boolean}
const users=ref<Member[]>([]),username=ref(''),password=ref(''),error=ref('')
/** 操作完成后以数据库中的状态重新渲染列表。 */
async function update(member?:Member,create=false){
  error.value=''
  try{
    if(member)await api('/admin/users/'+member.id,{enabled:!member.enabled},'PATCH')
    if(create){await api('/admin/users',{username:username.value,password:password.value});username.value=''}
    grants.value=await api<typeof grants.value>('/admin/grants')
    users.value=await api<Member[]>('/admin/users')
  }catch(e){error.value=(e as Error).message}finally{if(create)password.value=''}
}
void update()
</script>
<template>
<section class="panel">
<form @submit.prevent="update(undefined,true)">
<div class="pair"><label>用户名<input required pattern="[a-zA-Z0-9_\-]{2,32}" v-model="username" placeholder="2～32 位字母、数字、下划线或短横线"></label>
<label>初始密码<input type="password" autocomplete="new-password" required minlength="12" v-model="password" placeholder="至少 12 个字符，最多 72 字节"></label></div>
<div class="actions"><button>创建成员</button></div></form>
<p role="alert" v-if="error">{{error}}</p>
<div class="top" v-for="u in users" :key="u.id"><strong>{{u.username}}</strong>
<span v-if="u.admin">管理员</span><template v-else>
<button v-for="repo in repos" :key="repo" class="light" @click="change(u.id,repo)">{{allowed(u.id,repo)?'撤销':'授权'}} · {{repo}}</button>
<button class="light" @click="update(u)">{{u.enabled?'停用':'恢复'}}</button></template></div>
</section>
</template>
