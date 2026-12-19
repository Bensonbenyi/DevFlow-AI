<!-- 统一管理登录和会话失效，退出时销毁所有任务视图和订阅。 -->
<script setup lang="ts">
import {ref,onUnmounted} from 'vue'
import {api} from './api'
const ready=ref(false),signedIn=ref(false),username=ref(''),password=ref(''),error=ref(''),busy=ref(false)
/** 服务端确认登录后才挂载任务页面。 */
async function check(){
  try{await api('/me');signedIn.value=true}
  catch{signedIn.value=false}finally{ready.value=true}
}
/** 凭据只在本次登录使用。 */
async function login(){
  busy.value=true
  try{await api('/login',{username:username.value,password:password.value});signedIn.value=true;error.value=''}
  catch(e){error.value=(e as Error).message}
  finally{password.value='';busy.value=false}
}
/** 立即清除已失效会话的内容。 */
function clear(){signedIn.value=false}
window.addEventListener('signed-out',clear)
onUnmounted(()=>window.removeEventListener('signed-out',clear))
void check()
</script>
<template>
<RouterView v-if="signedIn"/>
<main v-else-if="ready" style="max-width:430px;margin:10vh auto">
<form class="panel" @submit.prevent="login">
<small>DevFlow AI</small><h1>登录工作台</h1>
<label>用户名<input required autocomplete="username" v-model="username"></label>
<label>密码<input required type="password" autocomplete="current-password" v-model="password"></label>
<p role="alert" v-if="error">{{error}}</p>
<div class="actions"><button :disabled="busy">登录</button></div>
</form></main>
</template>
