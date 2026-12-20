/** 统一定义 v1 请求、响应和事件类型。 */
export type Repo={repoId:string,branch:string,source:string,directory:boolean}
export type Options={reviewers?:string[],codex:boolean,repositories:Repo[],agent:string,model:string,thinking:boolean,configured:boolean,user:string,admin:boolean}
export type Summary={id:string,creator:string,accessible:boolean,agent:string,title:string|null,status:string,position:number|null,queuedAt:string,startedAt:string|null,finishedAt:string|null}
export type Page={capacity:number,running:number,queued:number,total:number,items:Summary[]}
export type Form={reviewAgent?:string|null,agent:string,sourceTaskId?:string,title:string,repoId:string,branch:string,file:string|null,scope:'file'|'directory',description:string,acceptanceCriteria:string}
export type FileStat={path:string,kind:'added'|'deleted'|'modified',added:number,deleted:number}
export type AgentUsage={version:string,elapsedMs:number,calls:number,tokens:number|null}
export type AgentReview={digest:string,status:string,note:string,implementation:AgentUsage,review:AgentUsage}
export type Preview={agentReview?:AgentReview,verification?:string,patch:string,files:FileStat[]}
export type Task={expiredAt?:string|null,version:number,id:string,source:string,input:Form,sha:string,status:string,reason:string|null,reviewer:string,reviewedAt:string,actions:string[],comment:string}
export type ModelCall={step:number,outcome:string,reportedModel:string|null,totalTokens:number|null,tool:string|null,elapsedMs:number|null}
export type Progress={call?:ModelCall|null,taskId:string,seq:number,type:string,message:string,at:string}
/** 标记服务端拒绝访问，便于页面及时清除已撤权的内容。 */
export class AccessDenied extends Error {}
export const base='/api/v1'
/** 写入前获取当前会话的新令牌，登录和退出导致的轮换不会沿用旧值。 */
export async function api<T>(path:string,body?:unknown,method='POST'):Promise<T>{
  const csrf=body?await api<{token:string}>('/csrf'):undefined
  const response=await fetch(base+path,csrf?{method,headers:{'Content-Type':'application/json','X-CSRF-TOKEN':csrf.token},body:JSON.stringify(body)}:{})
  if(!response.ok){
    if(response.status===401){
      if(path!=='/login')window.dispatchEvent(new Event('signed-out'))
      throw new Error(path==='/login'?'用户名或密码错误，或账号已停用':'请重新登录')
    }
    const error=await response.json().catch(()=>({}))
    const fallback=response.status===403?'没有访问权限或会话已失效':response.status===409?'记录已存在或状态已变化':'请求失败，请检查输入'
    const message=error.message?error.message+' · '+error.code:fallback
    if(response.status===403)throw new AccessDenied(message)
    throw new Error(message)
  }
  return path.endsWith('/diff')?response.text() as Promise<T>:response.json()
}
