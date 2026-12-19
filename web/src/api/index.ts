/** 统一定义 v1 请求、响应和事件类型。 */
export type Repo={repoId:string,branch:string,source:string,directory:boolean}
export type Options={repositories:Repo[],agent:string,model:string,thinking:boolean,configured:boolean,user:string}
export type Summary={id:string,title:string,status:string,position:number|null,queuedAt:string,startedAt:string|null,finishedAt:string|null}
export type Page={capacity:number,running:number,queued:number,total:number,items:Summary[]}
export type Form={title:string,repoId:string,branch:string,file:string|null,scope:'file'|'directory',description:string,acceptanceCriteria:string}
export type FileStat={path:string,kind:'added'|'deleted'|'modified',added:number,deleted:number}
export type Preview={patch:string,files:FileStat[]}
export type Task={version:number,id:string,source:string,input:Form,sha:string,status:string,reason:string|null,actions:string[],comment:string}
export type ModelCall={step:number,outcome:string,reportedModel:string|null,totalTokens:number|null,tool:string|null,elapsedMs:number|null}
export type Progress={call?:ModelCall|null,taskId:string,seq:number,type:string,message:string,at:string}
export const base='/api/v1'
/** 调用同源接口，区分补丁正文、JSON 结果和业务错误。 */
export async function api<T>(path:string,body?:unknown):Promise<T>{
  const response=await fetch(base+path,body?{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}:{})
  if(!response.ok){
    const error=await response.json()
    throw new Error(error.message+' · '+error.code)
  }
  return path.endsWith('/diff')?response.text() as Promise<T>:response.json()
}
