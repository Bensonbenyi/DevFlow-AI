<!-- 管理员创建成员、停用和恢复账号。 -->
<script setup lang="ts">
import {ref} from 'vue'
import {api} from '../../api'
type Member={id:string,username:string,admin:boolean,enabled:boolean}
const users=ref<Member[]>([]),username=ref(''),password=ref(''),error=ref('')
/** 操作完成后以数据库中的状态重新渲染列表。 */
async function update(member?:Member,create=false){
  error.value=''
  try{
    if(member)await api('/admin/users/'+member.id,{enabled:!member.enabled},'PATCH')
    if(create){await api('/admin/users',{username:username.value,password:password.value});username.value=''}
    users.value=await api<Member[]>('/admin/users')
  }catch(e){error.value=(e as Error).message}finally{password.value=''}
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
<span v-if="u.admin">管理员</span><button v-else class="light" @click="update(u)">{{u.enabled?'停用':'恢复'}}</button></div>
</section>
</template>
