import assert from 'node:assert/strict'
import { join } from 'node:path'
import { readdirSync, statSync } from 'node:fs'
import { spawn } from 'node:child_process'
import { once } from 'node:events'
import { setTimeout as delay } from 'node:timers/promises'

export function recorder(page, dir, record, modelLabel, live) {
  const frames = []
  const scenes = ['同一会话追问','已读边界','分项回答','核对引文','确认与重放']
  let start
  let seq = 0
  async function open() {
    await page.evaluate(modelLabel=>{
      const overlay = document.createElement('aside')
      overlay.style.cssText = 'position:fixed;z-index:2147483646;left:42px;bottom:82px;width:858px;pointer-events:none;color:white;background:#103837;border-radius:8px;font:16px/1.55 Microsoft YaHei,sans-serif;box-shadow:0 9px 26px #0f22222b;overflow:hidden'
      overlay.innerHTML = '<div style="padding:16px 24px 17px"><div style="display:flex;justify-content:space-between;color:#bbded3"><b id="demo-scene" style="color:#ffda93"></b><span>真实 Spring Boot / SSE · 隔离 PostgreSQL　|　本机规则模型替身 · 哈希嵌入</span></div><div id="demo-copy" style="font-size:24px;font-weight:600;margin:9px 0 5px"></div><div id="demo-trace" style="font:17px/1.6 Consolas,Microsoft YaHei;color:#d0e9df"></div></div><div style="height:4px;background:#36605d"><div id="demo-progress" style="height:100%;background:#f3ba62;transition:width .5s"></div></div>'
      const source = overlay.querySelector('span')
      source.textContent = '真实 Spring Boot / SSE · 隔离 PostgreSQL　|　'+modelLabel+' · 本机哈希嵌入'
      const dot = document.createElement('div')
      dot.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483647;left:-70px;top:-70px;width:26px;height:26px;transform:translate(-50%,-50%);border:2px solid #c47612;border-radius:50%;background:#fbad3840;transition:left .21s,top .21s'
      document.addEventListener('mousemove',e=>{
        dot.style.left=e.clientX+'px'
        dot.style.top=e.clientY+'px'
      })
      document.addEventListener('mousedown',()=>dot.animate([{scale:1},{scale:1.8,background:'#f2a54185'},{scale:1}],340))
      document.body.append(overlay,dot)
    },modelLabel)
  }
  async function caption(scene,copy,trace,seconds=6) {
    await page.evaluate(([scene,label,copy,trace])=>{
      document.querySelector('#demo-scene').textContent='0'+scene+' / 05　'+label
      document.querySelector('#demo-copy').textContent=copy
      document.querySelector('#demo-trace').textContent=trace
      document.querySelector('#demo-progress').style.width=scene*20+'%'
      if(document.querySelector('#demo-copy').offsetHeight>42 || document.querySelector('#demo-trace').offsetHeight>31)
        throw Error('Caption overflow')
    },[scene,scenes[scene-1],copy,trace])
    if(record && !start){
      start = performance.now()
      await page.screencast.start({size:page.viewportSize(),quality:93,onFrame:({data})=>{
        frames.push({data,time:performance.now()-start})
      }})
    }
    seq++
    if(record) await delay(seconds*435)
    else if([1,5,10,13,16,19].includes(seq)) await page.screenshot({path:join(dir,'scene-'+seq+'.jpg')})
  }
  async function click(target) {
    if(record) {
      await target.hover()
      await delay(275)
    }
    await target.click()
    if(record) await delay(350)
  }
  async function type(field,text) {
    if(!record) return field.fill(text)
    await click(field)
    for(const ch of text) {
      await page.keyboard.insertText(ch)
      await delay(56)
    }
    await delay(460)
  }
  async function finish(){
    if(!record || !start) return
    const elapsed = performance.now()-start
    await page.screencast.stop()
    assert(frames.length>100)
    console.log('Captured',frames.length,'frames in',Math.round(elapsed/1000),'s')
    await encode(frames,elapsed,join(dir,live?'reading-agent-deepseek.webm':'reading-agent-real.webm'))
  }
  return {open,caption,click,type,finish}
}

// Retime the actual screencast at a constant ratio, retaining pauses to read subtitles.
async function encode(frames,elapsed,out){
  const root = join(process.env.LOCALAPPDATA,'ms-playwright')
  const ffmpeg = join(root,readdirSync(root).find(n=>/^ffmpeg-\d+$/.test(n)),'ffmpeg-win64.exe')
  const fps = 10
  const count = 204*fps
  const proc = spawn(ffmpeg,['-n','-loglevel','error','-f','image2pipe','-framerate',String(fps),
    '-c:v','mjpeg','-i','pipe:0','-an','-c:v','libvpx-vp9','-pix_fmt','yuv420p','-b:v','2800k',
    '-crf','14','-deadline','realtime','-cpu-used','7','-threads','5','-row-mt','1',out],
    {windowsHide:true,stdio:['pipe','ignore','inherit']})
  const exit = once(proc,'exit')
  let idx = 0
  for(let i=0;i<count;i++){
    while(frames[idx+1]?.time <= elapsed*i/count) idx++
    if(!proc.stdin.write(frames[idx].data)) await once(proc.stdin,'drain')
  }
  proc.stdin.end()
  assert.equal((await exit)[0],0)
  assert(statSync(out).size>100000)
  console.log('Complete:',out)
}
