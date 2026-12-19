/** 管理任务事件订阅、重连状态及组件卸载清理。 */
import { ref, onUnmounted } from 'vue'
import { base, type Progress } from '../../api'
/** 丢弃其他任务及已经显示过的序号。 */
export function append(events:Progress[],id:string,event:Progress){
  if(event.taskId===id && event.seq>(events.at(-1)?.seq??0)) events.push(event)
}
/** 把订阅生命周期绑定到当前组件。 */
export function useTaskEvents(){
  const entries=ref<Progress[]>([]), reconnecting=ref(false)
  let source:EventSource|undefined
  /** 断开旧连接并清空当前任务的回放。 */
  function close(){ source?.close();source=undefined;reconnecting.value=false;entries.value=[] }
  // 详情请求可能在组件卸载后才返回，届时也不能再新建连接。
  let disposed=false
  onUnmounted(()=>{disposed=true;close()})
  /** 订阅状态、阶段和日志，收到结束事件后停止重连。 */
  function connect(id:string,done:()=>void){
    if(disposed)return
    close()
    const stream=source=new EventSource(base+'/tasks/'+id+'/events')
    stream.onerror=()=>{if(source===stream)reconnecting.value=true}
    stream.onopen=()=>{if(source===stream)reconnecting.value=false}
    for(const type of ['status','phase','log']) stream.addEventListener(type,e=>{
      if(stream===source)append(entries.value,id,JSON.parse((e as MessageEvent).data))
    })
    stream.addEventListener('end',()=>{
      stream.close()
      if(source!==stream)return
      source=undefined
      reconnecting.value=false
      done()
    })
  }
  return {entries,connect,close,reconnecting}
}
