/** 验证浏览器重连后的事件处理。 */
import {test,expect} from 'vitest'
import {append} from './useTaskEvents'
import type {Progress} from '../../api'
/** 混入重复序号和其他任务事件后只保留当前任务的新事件。 */
test('重连去重并隔离其他任务',()=>{
  const list:Progress[]=[]
  for(const [taskId,seq] of [['1',1],['1',1],['2',2],['1',2],['1',1]] as const)
    append(list,'1',{taskId,seq,type:'log',message:'ok',at:''})
  expect(list.map(e=>e.seq)).toEqual([1,2])
})
