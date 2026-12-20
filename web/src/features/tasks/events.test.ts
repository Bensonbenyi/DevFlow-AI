/** 验证浏览器重连后的事件处理。 */
import {test,expect} from 'vitest'
import {progressText,verificationText} from './progress'
import {append} from './useTaskEvents'
import type {Progress} from '../../api'
/** 混入重复序号和其他任务事件后只保留当前任务的新事件。 */
test('重连去重并隔离其他任务',()=>{
  const list:Progress[]=[]
  for(const [taskId,seq] of [['1',1],['1',1],['2',2],['1',2],['1',1]] as const)
    append(list,'1',{taskId,seq,type:'log',message:'ok',at:''})
  expect(list.map(e=>e.seq)).toEqual([1,2])
})

/** 入队首事件沿用原有的状态事件格式。 */
test('入队与执行状态能分别回放',()=>{
  const event={taskId:'1',seq:1,type:'status',message:'QUEUED',at:''}
  expect(progressText(event)).toBe('排队中')
  expect(progressText({...event,seq:2,message:'RUNNING'})).toBe('执行中')
})

/** 旧状态消息与新调用事件均展示中文原因，未知用量不显示为零。 */
test('失败记录包含具体轮次、工具与中文原因',()=>{
  const event={taskId:'1',seq:2,type:'status',message:'STOPPING / TIMEOUT',at:''}
  expect(progressText(event)).toBe('正在停止并清理工作区 · 执行超时')
  expect(progressText({...event,message:'FAILED / STEP_LIMIT'})).toContain('调用次数上限')
  const call={step:3,tool:'replace_text',reportedModel:null,totalTokens:null,elapsedMs:23,outcome:'TOOL_DENIED'}
  const summary=progressText({...event,type:'log',call})
  expect(summary).toContain('第 3 轮 · 替换文本 · 工具调用超出授权范围')
  expect(summary).not.toContain('tokens')
  expect(summary).toContain('用量未知')
  expect(progressText({...event,message:'FAILED / TOKEN_LIMIT'})).toContain('Token 预算')
})

/** 普通日志即使恰好包含状态代码也应原样展示。 */
test('保留日志中的标签、分隔符和状态字面量',()=>{
  const message='<b>HTML</b> / RUNNING / FAILED'
  expect(progressText({taskId:'1',seq:1,type:'log',message,at:''})).toBe(message)
})

/** 历史记录、失败与通过必须给出不同验收提示。 */
test('只按最终补丁的独立验证结果展示结论',()=>{
  expect(verificationText()).toContain('未自动运行测试')
  expect(verificationText('NOT_RUN')).toContain('未自动运行测试')
  expect(verificationText('VERIFY CHECK_FAILED round=2')).toContain('测试失败')
  expect(verificationText('VERIFY PASS round=2')).toContain('仍需人工验收')
})

/** 独立与子会话显示执行者，错误和超时均不能显示为通过。 */
test('只读审查事件保留执行者和失败原因',()=>{
  const event={taskId:'2',seq:8,type:'phase',message:'REVIEW_RESULT / REVIEW_FAILED',at:''}
  expect(progressText(event)).toBe('独立审查结果 · 只读复核失败')
  const call={step:4,tool:'independent_review',outcome:'TIMEOUT',elapsedMs:60,totalTokens:null,reportedModel:null}
  expect(progressText({...event,type:'log',call})).toContain('独立审查 · 执行超时')
  expect(progressText({...event,type:'log',call:{...call,tool:'sub_review',outcome:'STARTED'}})).toContain('只读子 Agent')
})
