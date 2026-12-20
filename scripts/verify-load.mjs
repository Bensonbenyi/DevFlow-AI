// 在测试端口使用三个隔离登录会话，统计 HTTP 列表和浏览器实际渲染日志的延迟。
import {chromium} from '../.local/i05/node_modules/playwright-core/index.mjs'
import assert from 'node:assert/strict'
import {randomUUID} from 'node:crypto'
const [port,id]=process.argv.slice(2)
const remote=port==='18443' && process.env.P02_PIN
const origin=(remote?'https://localhost:':'http://127.0.0.1:')+port
const browser=await chromium.launch({channel:'chrome',args:remote?['--ignore-certificate-errors-spki-list='+remote]:[]})
// 只向本机临时端口提交登录和开户信息。
async function post(context,path,data,method='POST'){
  const {token}=await (await context.request.get(origin+'/api/v1/csrf')).json()
  const response=await context.request.fetch(origin+'/api/v1/'+path,{method,data,headers:{Origin:origin,'X-CSRF-TOKEN':token}})
  assert.ok(response.ok(),path+' '+response.status())
  return response.json()
}
// 取排序后的第 95 百分位。
function p95(values){return values.sort((a,b)=>a-b)[Math.ceil(values.length*.95)-1]}
try{
  const admin=await browser.newContext(),clients=[admin]
  await post(admin,'login',{username:'admin',password:process.env.DEVFLOW_ADMIN_PASSWORD})
  for(let i=0;i<2;i++){
    const user={username:'load'+randomUUID().slice(0,8),password:randomUUID()}
    const member=await post(admin,'admin/users',user)
    await post(admin,'admin/repositories/greeting-demo/members/'+member.id,{},'PUT')
    const context=await browser.newContext()
    await post(context,'login',user)
    clients.push(context)
  }
  const page=await admin.newPage()
  await page.goto(origin+'/#/'+id)
  await page.locator('.entry').first().waitFor({timeout:15000})
  // DOM 变化后在下一帧采样，时间从服务端写日志前开始计算。
  await page.evaluate(()=>{
    window.samples=[]
    new MutationObserver(()=>requestAnimationFrame(()=>{
      const rows=[...document.querySelectorAll('.entry')].filter(row=>row.textContent.includes('sample-'))
      for(const row of rows.slice(window.samples.length)){
        const [,n,start]=row.textContent.match(/sample-(\d+)-(\d+)/)
        window.samples.push([Number(n),Date.now()-Number(start)])
      }
    })).observe(document.body,{childList:true,subtree:true})
  })
  let offset=0
  if(remote){
    // 取最短往返样本估计两个系统之间的时钟偏移。
    const samples=[]
    for(let i=0;i<8;i++){
      const t=Date.now(),server=await (await admin.request.get(origin+'/api/v1/admin/clock')).json(),end=Date.now()
      samples.push({delay:end-t,offset:server-(end+t)/2})
    }
    samples.sort((a,b)=>a.delay-b.delay)
    offset=samples[0].offset
    console.log('clock',samples[0])
    await post(admin,'admin/start-test',{})
  }
  console.log('READY')
  const elapsed=[],start=Date.now()
  for(let i=0;i<36;i++){
    await new Promise(resolve=>setTimeout(resolve,Math.max(0,start+i*5000-Date.now())))
    await Promise.all(clients.map(async client=>{
      const begin=performance.now()
      const response=await client.request.get(origin+'/api/v1/tasks?view=team')
      assert.ok(response.ok())
      const queue=await response.json()
      assert.equal(queue.running,1)
      elapsed.push(Math.ceil(performance.now()-begin))
    }))
  }
  await page.waitForFunction(()=>window.samples.length>=180,null,{timeout:18000})
  const samples=await page.evaluate(()=>window.samples)
  assert.deepEqual(samples.map(([n])=>n),Array.from({length:180},(_,i)=>i+1))
  const list=p95(elapsed),logs=p95(samples.map(([,ms])=>ms+offset))
  console.log('list n='+elapsed.length+' p95-ms='+list+' logs n='+samples.length+' p95-ms='+logs)
  assert.ok(list<=1000&&logs<=2000)
}finally{await browser.close()}
