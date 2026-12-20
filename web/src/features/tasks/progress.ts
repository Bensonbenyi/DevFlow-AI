/** 将任务状态、失败原因和逐轮调用转换为中文，同时支持旧版事件回放。 */
import type {Progress} from '../../api'

const labels:Record<string,string>={
  CANCELED:'已取消',QUEUED:'排队中',PREPARE:'准备环境',RUNNING:'执行中',STOPPING:'正在停止并清理工作区',PENDING_REVIEW:'待验收',
  ACCEPTED:'已通过',REJECTED:'已驳回',FAILED:'执行失败',EDIT:'编辑文件',CHECK:'检查补丁',
  TIMEOUT:'执行超时',TOOL_DENIED:'工具调用超出授权范围或参数不合法',
  STEP_LIMIT:'已达到调用次数上限，请缩小任务范围',TOKEN_LIMIT:'已用尽本任务的 Token 预算',
  USAGE_UNKNOWN:'模型未报告用量，已停止后续调用',MODEL_BUSY:'模型调用名额已占用',NO_CHANGES:'未产生文件改动',
  INTERRUPTED:'服务重启，任务已中断',PREPARE_FAILED:'无法准备工作区',
  DIFF_BLOCKED:'补丁未通过范围或内容检查',ARTIFACT_FAILED:'补丁验证或保存失败',
  SENSITIVE_CONTENT:'检测到敏感内容，已停止操作',AGENT_FAILED:'模型调用失败或响应无效',
  list_files:'列出文件',search:'搜索文本',create_file:'新建文件',
  read_file:'读取文件',replace_text:'替换文本',finish:'结束编辑',unknown:'未知工具',
  OK:'成功',NO_MATCH:'原文无法唯一匹配，未修改文件'
}

/** 未知代码保留原值，便于对照新版服务端诊断。 */
export function describe(code:string){
  return Object.hasOwn(labels,code)?labels[code]:code
}

/** 优先展示结构化轮次和结果，历史状态消息按原有分隔符解析。 */
export function progressText(event:Progress){
  const call=event.call
  if(!call && event.type==='log')return event.message
  if(!call)return event.message.split(' / ').map(describe).join(' · ')
  const prefix='第 '+call.step+' 轮'
  if(call.outcome==='STARTED')return prefix+' · 开始调用模型'
  return [prefix,call.reportedModel,call.tool?describe(call.tool):'模型调用',describe(call.outcome),
    call.elapsedMs==null?'':call.elapsedMs+' ms',call.totalTokens==null?'用量未知':call.totalTokens+' tokens']
    .filter(Boolean).join(' · ')
}
