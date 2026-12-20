// 用本地构建产物和固定接口响应验证开关、任务范围、重做及验证提示，不发起模型调用。
import assert from 'node:assert/strict'
import {chromium} from '../.local/i05/node_modules/playwright-core/index.mjs'
const browser=await chromium.launch({channel:'chrome'})
try{
  const page=await browser.newPage()
  page.setDefaultTimeout(5000)
  let enabled=false,submission
  const input={agent:'builtin',scope:'file',title:'示例',file:'Greeting.java',description:'修改',acceptanceCriteria:'检查',repoId:'demo',branch:'main'}
  // 拦截全部请求，只有编译产物从本机文件读取。
  await page.route('**/*',async route=>{
    const request=route.request()
    const path=new URL(request.url()).pathname
    if(path==='/'||/^\/assets\/[\w.-]+$/.test(path))
      return route.fulfill({path:'web/dist'+(path==='/'?'/index.html':path)})
    let json={}
    if(path.endsWith('/options'))json={admin:true,reviewers:enabled?['builtin','codex']:[],user:'admin',codex:enabled,configured:true,agent:'builtin',
      repositories:[{repoId:'demo',branch:'main',directory:true}]}
    else if(path.endsWith('/csrf'))json={token:'fixture'}
    else if(path.endsWith('/admin/agents/codex')){
      assert.equal(request.method(),'PATCH')
      enabled=request.postDataJSON().enabled
      json={enabled}
    }else if(path.includes('/admin/'))json=[]
    else if(path.endsWith('/tasks/1'))json={id:'1',input,status:'REJECTED',actions:['download','redo'],version:1}
    else if(path.endsWith('/diff'))json={files:[],patch:'',verification:'VERIFY CHECK_FAILED round=2',
      agentReview:{status:'TIMEOUT',note:'审查未完成',digest:'a'.repeat(64),
        implementation:{version:'builtin',elapsedMs:90,calls:3,tokens:35},review:{version:'Codex CLI',elapsedMs:100,calls:1,tokens:null}}}
    else if(path.endsWith('/events'))return route.fulfill({contentType:'text/event-stream',body:'event: end\ndata: {}\n\n'})
    else if(path.endsWith('/tasks')&&request.method()==='POST'){
      submission=request.postDataJSON()
      json={id:'2'}
    }else if(path.endsWith('/tasks/2'))json={id:'2',input:submission,status:'FAILED',actions:[],version:1}
    return route.fulfill({json})
  })
  const home='http://127.0.0.1:18973/#/'
  await page.goto(home+'admin')
  await page.getByText('启用 Codex',{exact:true}).click()
  await page.getByText('禁用 Codex',{exact:true}).waitFor()
  await page.goto(home)
  await page.getByLabel('授权范围').selectOption('directory')
  assert.equal(await page.getByLabel('独立审查').locator('option').count(),2)
  await page.getByLabel('Agent').selectOption('codex')
  await page.getByLabel('独立审查').selectOption('builtin')
  assert.equal(await page.getByLabel('授权范围').inputValue(),'file')
  assert.equal(await page.getByLabel('授权范围').locator('option').count(),1)
  await page.goto(home+'1')
  await page.getByText(/离线测试失败/).waitFor()
  await page.getByText('独立审查 · 执行超时').waitFor()
  await page.getByText('复制重做',{exact:true}).click()
  await page.getByLabel('重做 Agent').selectOption('codex')
  await page.getByLabel('独立审查').selectOption('builtin')
  await page.getByText('提交重做',{exact:true}).click()
  await page.waitForURL(home+'2')
  assert.equal(submission.agent,'codex')
  assert.equal(submission.reviewAgent,'builtin')
  assert.equal(submission.sourceTaskId,'1')
  await page.goto(home+'admin')
  await page.getByText('禁用 Codex',{exact:true}).click()
  await page.getByText('启用 Codex',{exact:true}).waitFor()
  await page.goto(home)
  await page.getByLabel('授权范围').waitFor()
  assert.equal(await page.getByLabel('Agent').count(),0)
  console.log('Chrome: agent selection, scope, evidence, redo and disable passed')
}finally{await browser.close()}
