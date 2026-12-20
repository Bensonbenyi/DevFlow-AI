/** 封装任务提交和详情查询，共享会话与错误处理。 */
import {api,type Task,type Preview} from './index'
/** 提交新任务或基于原提交重做。 */
export function createTask(input:object){return api<Task>('/tasks',input)}
/** 读取当前任务快照。 */
export function getTask(id:string){return api<Task>('/tasks/'+id)}
/** 只对已发布的补丁请求文件统计。 */
export function getPreview(id:string){return api<Preview>('/tasks/'+id+'/diff?format=json')}
