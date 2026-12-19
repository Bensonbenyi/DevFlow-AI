// 使用隔离的 Chrome 会话验证真实 Vue 页面、原生 EventSource 游标和跨页面验收同步。
import assert from 'node:assert/strict'
import http from 'node:http'
import { chromium } from '../.local/i05/node_modules/playwright-core/index.mjs'

const [port,id,mode]=process.argv.slice(2)
const path='/api/v1/tasks/'+id
const cursors=[]
let connection,offline=false
// 仅代理本机临时测试端口，断网期间拒绝新连接，恢复时允许浏览器自行重试。
const proxy=http.createServer((req,res)=>{
  if(offline)return res.destroy()
  const headers={...req.headers,host:'127.0.0.1:'+port}
  if(headers.origin){
    if(headers.origin!=='http://127.0.0.1:'+proxy.address().port)return res.destroy()
    headers.origin='http://'+headers.host
  }
  if(req.url===path+'/events'){
    cursors.push(headers['last-event-id']??'0')
    connection=res
  }
  const upstream=http.request({hostname:'127.0.0.1',port,path:req.url,method:req.method,headers},reply=>{
    res.writeHead(reply.statusCode,reply.headers)
    reply.pipe(res)
  })
  res.on('close',()=>upstream.destroy())
  upstream.on('error',()=>res.destroy())
  req.pipe(upstream)
})
const browser=await chromium.launch({channel:'chrome'})
try{
  await new Promise(resolve=>proxy.listen(0,'127.0.0.1',resolve))
  const page=await browser.newPage()
  const base='http://127.0.0.1:'+proxy.address().port
  await page.goto(base+'/#/'+id)
  await page.getByLabel('用户名',{exact:true}).fill('admin')
  await page.getByLabel('密码',{exact:true}).fill(process.env.DEVFLOW_ADMIN_PASSWORD)
  await page.getByRole('button',{name:'登录',exact:true}).click()
  const entries=page.locator('.entry')
  if(mode==='logs'){
    await page.locator('.entry').filter({hasText:'执行失败'}).first().waitFor()
    const text=(await entries.allTextContents()).join('')
    assert.ok(text.includes('<b>HTML</b> [已脱敏]')&&!text.includes('fixtureI05Credential'))
    assert.equal(await page.locator('.entry b').count(),0)
    assert.equal(text.split('后续日志已截断').length,2)
    assert.ok(text.includes('执行失败'))
  }else{
    await entries.filter({hasText:/line-8$/}).waitFor()
    offline=true
    connection.destroy()
    await page.waitForTimeout(10000)
    offline=false
    // 每次完整回放都要求编号严格连续，终态后不再重连。
    async function checkLines(){
      await entries.filter({hasText:'待验收'}).waitFor()
      const lines=(await entries.allTextContents()).flatMap(s=>s.match(/line-\d+/g)??[])
      assert.deepEqual(lines,Array.from({length:30},(_,i)=>'line-'+(i+1)))
    }
    await checkLines()
    assert.deepEqual(cursors,['0','10'])
    await page.reload()
    await checkLines()
    await page.getByRole('button',{name:'通过',exact:true}).waitFor()
    // 等待 Java 端完成待验收历史的比对，避免验收事件与回放断言竞争。
    await new Promise(resolve=>process.stdin.once('data',resolve))
    process.stdin.pause()
    const response=await page.request.post(base+path+'/review',{headers:{Origin:base,'X-CSRF-TOKEN':(await (await page.request.get(base+'/api/v1/csrf')).json()).token},data:{decision:'ACCEPT',comment:''}})
    assert.ok(response.ok())
    await page.locator('strong').filter({hasText:'已通过'}).waitFor({timeout:8000})
    assert.deepEqual(cursors,['0','10','0'])
  }
  console.log('Chrome',mode,id,cursors)
}finally{
  await browser.close()
  proxy.closeAllConnections()
  proxy.close()
}
