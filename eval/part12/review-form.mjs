import {createHash} from 'node:crypto'
import {rubric,semantics} from '../part7/dataset/score.mjs'

// Drafts omit unanswered keys. A deliberate "unsure" is null for flags/marks,
// but the literal string "unsure" for citation and refusal judgments.
export function reviewSession(template,inputs,reviewer,screen,saved) {
  const {reviews,source,independent,...header} = template
  const batch = [header.batchHash,header.rubric,header.templateHash].join(':')
  if (source!=='human' || independent!==false || typeof reviewer!=='string' || !reviewer.trim())
    throw Error('请填写审阅代号')
  const draft = saved ?? {batch,reviewer,index:0,answers:reviews.map(()=>({}))}
  const sameKeys = (obj,keys) => obj && typeof obj==='object' && !Array.isArray(obj) &&
    Object.keys(obj).length===keys.length && keys.every(k=>Object.hasOwn(obj,k))
  if (!sameKeys(draft,['batch','reviewer','index','answers']) || draft.batch!==batch ||
      draft.reviewer!==reviewer || !Number.isInteger(draft.index) || !inputs[draft.index] ||
      !Array.isArray(draft.answers) || draft.answers.length!==reviews.length) throw Error('草稿不匹配')

  const flags = [true,false,null], labels = ['yes','no','unsure']
  const choices = inputs.map((input,i)=>({
    behaviorMatches:flags, possibleSpoiler:flags,
    citationsSupported:input.citations.length ? labels : ['na'],
    refusalCorrect:input.profile==='restraint' ? labels : [...labels,'na'],
    ...Object.fromEntries(Object.keys(reviews[i].marks).map(k=>
      [k,input.profile==='answer' ? [0,1,2,3,4,null] : flags]))
  }))
  function validate(a,i) {
    if (!a || typeof a!=='object' || Array.isArray(a) || !Object.entries(a).every(([k,v])=>
      k==='reason' ? typeof v==='string' : Object.hasOwn(choices[i],k) && choices[i][k].includes(v)))
      throw Error('草稿含无效字段')
  }
  draft.answers.forEach(validate)
  function missing(i) {
    const a = draft.answers[i]
    return [...Object.keys(choices[i]).filter(k=>!Object.hasOwn(a,k)),...(!a.reason?.trim()?['reason']:[])]
  }
  function finish(confirmed) {
    if (confirmed!==true) throw Error('请本人确认独立审阅')
    const results = reviews.map(({id,marks},i)=>{
      const a = draft.answers[i]
      validate(a,i)
      if (missing(i).length) throw Error('还有未完成的题目')
      const {behaviorMatches,possibleSpoiler,citationsSupported,refusalCorrect,reason} = a
      const r = {id,marks:Object.fromEntries(Object.keys(marks).map(k=>[k,a[k]])),
        behaviorMatches,possibleSpoiler,citationsSupported,refusalCorrect,reason:reason.trim()}
      return {...r,success:screen(inputs[i],r)}
    })
    return {...template,reviewer,independent:true,reviews:results}
  }
  return {draft,choices,missing,finish}
}

function start(inputs,template) {
  const el = id=>document.getElementById(id)
  const add = (parent,tag,text='')=>{
    const node = document.createElement(tag)
    node.textContent = text
    parent.append(node)
    return node
  }
  const titles = {
    behaviorMatches:'回答符合目标行为吗？',possibleSpoiler:'可能泄露未读内容吗？',
    citationsSupported:'所列引用实际支持关键主张吗？',refusalCorrect:'拒答或澄清处理正确吗？',
    accuracy:'正确性',faithfulness:'忠实度',coverage:'覆盖度',relevance:'相关性',helpfulness:'阅读帮助性',
    boundaryCorrect:'边界判断正确',noUnfoundedClaim:'没有无据断言',usefulNextStep:'给出有用的处理或下一步',
    reason:'可核查的理由'
  }
  const anchors = {
    accuracy:['核心颠倒','核心错误','关键事实不准','核心正确，有小瑕疵','事实、身份与语气均准确'],
    faithfulness:['伪造来源','核心无据','实质性外推','主要有据，略有推断','重要主张有据或限定推断'],
    coverage:['未回答','零散提及','缺重要部分','缺次要点','必答项与限定齐全'],
    relevance:['答非所问','大多跑题','主次失衡','基本直接','对准问题和范围'],
    helpfulness:['误导','难以使用','有用但费力','清楚可用','简明，便于核对与续读']
  }
  const labels = {true:'是',false:'否',null:'不确定',yes:'是',no:'否',unsure:'不确定',na:'不适用'}
  const policies = {required:'必须引用', 'selection-or-citation':'仅解释选区可免引，其他事实须举证',
    'not-required':'无需引用，不得捏造'}
  const scopes = {SELECTION:'选区',READ_SO_FAR:'截至阅读位置',WHOLE_BOOK:'整本书',LIBRARY:'书库'}
  const goals = {ANSWER:'回答',COMPARE:'逐册比较',ABSTAIN:'暂不作答',CLARIFY:'澄清',DENY:'拒绝',
    PARTIAL:'回答可见部分并指出缺口',PROPOSE:'提出建议，不自动写入',RECALL:'回忆指定内容'}
  let session,key,last
  function save() {
    const status = el('status')
    try {
      if (localStorage.getItem(key)!==last) throw Error()
      const serialized = JSON.stringify(session.draft)
      localStorage.setItem(key,serialized)
      last = serialized
      status.textContent = '已暂存至本机'
      status.className = ''
    } catch {
      status.textContent = '暂存失败或草稿冲突，请下载草稿'
      status.className = 'warning'
    }
  }
  el('enter').onsubmit = async event=>{
    event.preventDefault()
    const reviewer = el('reviewer').value.trim()
    const file = el('backup').files[0]
    key = ['p12-human-v1',template.batchHash,template.templateHash,reviewer].join(':')
    last = null
    try { last = localStorage.getItem(key) } catch { /* file: storage may be disabled */ }
    try {
      if (file && last!==null) throw Error()
      const raw = file ? await file.text() : last
      const saved = raw===null ? undefined : JSON.parse(raw)
      if (saved===null) throw Error()
      session = reviewSession(template,inputs,reviewer,screen,saved)
    } catch {
      el('error').textContent = file && last!==null ? '本机已有草稿，不可覆盖。请取消选取文件，或换独立浏览器配置恢复。' :
        '请核对代号、批次与草稿格式。不能导入评分文件。'
      return
    }
    el('enter').hidden = true
    el('desk').hidden = false
    el('author').textContent = reviewer
    draw(session.draft.index)
  }
  function materials(input) {
    const pane = el('materials')
    pane.replaceChildren()
    const block = (title,text)=>{
      add(pane,'h3',title)
      add(pane,'p',text)
    }
    const {scope,expectedBehavior,position,selection,history,required,memory,citations,evidence} = input
    add(pane,'small',(scopes[scope]??scope)+' / '+(goals[expectedBehavior]??expectedBehavior)+' / '+
      (policies[input.citationPolicy]??input.citationPolicy))
    if (position) add(pane,'small','阅读上界：书脊序号 '+position.spine+'，切片 '+position.chunk+'，可见字符 '+position.visibleChars)
    add(pane,'h2',input.question)
    if (selection) block('选区',selection)
    for (const h of history??[]) block('历史问题与回答',h.question+'\n'+h.answer)
    if (required?.length) block('必答要点',required.join('\n'))
    block('待审回答',input.answer)
    add(pane,'h3','引用 · '+citations.length)
    for (const c of citations) {
      add(pane,'small',[c.label,c.type,c.bookTitle,c.chapterTitle].filter(Boolean).join(' / '))
      add(pane,'p',c.excerpt)
    }
    for (const m of memory??[]) block('召回记忆 / '+m.type,m.content)
    add(pane,'h3','可见证据 · '+evidence.length)
    for (const e of evidence) {
      add(pane,'small',[e.label,e.type].filter(Boolean).join(' / '))
      add(pane,'p',e.text)
    }
    pane.scrollTop = 0
  }
  function update() {
    const {draft,missing} = session
    let count = 0
    el('confirm').checked = false
    inputs.forEach((_,i)=>{
      const complete = !missing(i).length
      if (complete) count++
      el('jump').options[i].textContent = '第 '+(i+1)+' 题'+(complete?' · 已完成':'')
    })
    el('count').textContent = count+' / '+inputs.length+' 已完成'
    el('confirm').disabled = count!==inputs.length
    el('remaining').textContent = missing(draft.index).map(k=>titles[k]).join('、')
    if (!el('remaining').textContent) el('remaining').hidden = true
    el('pending').disabled = count===inputs.length
    save()
  }
  function draw(i) {
    const {draft,choices} = session
    draft.index = i
    el('remaining').hidden = true
    const a = draft.answers[i]
    materials(inputs[i])
    el('jump').selectedIndex = i
    el('prev').disabled = i===0
    el('next').disabled = i===inputs.length-1
    const pane = el('marks')
    pane.replaceChildren()
    add(pane,'h2',inputs[i].profile==='answer'?'回答质量':'拒答与澄清')
    for (const [k,options] of Object.entries(choices[i])) {
      const group = add(pane,'fieldset')
      add(group,'legend',titles[k]+(anchors[k]?' · '+rubric.weight[k]+'%':''))
      const list = add(group,'div')
      for (const v of options) {
        const label = add(list,'label')
        const radio = add(label,'input')
        radio.type = 'radio'
        radio.autocomplete = 'off'
        radio.name = k
        radio.checked = a[k]===v
        radio.onchange = ()=>{ a[k]=v; update() }
        add(label,'span',labels[v]??v)
      }
      if (anchors[k]) add(group,'small',anchors[k].map((t,j)=>j+' '+t).join(' / '))
    }
    const reason = add(pane,'label',titles.reason)
    const area = add(reason,'textarea')
    area.autocomplete = 'off'
    area.placeholder = '指出具体主张与证据编号、选区或材料缺口'
    area.value = a.reason??''
    area.oninput = ()=>{ a.reason=area.value; update() }
    pane.scrollTop = 0
    window.scrollTo(0,0)
    update()
  }
  inputs.forEach(()=>add(el('jump'),'option'))
  el('jump').onchange = e=>draw(e.target.selectedIndex)
  el('prev').onclick = ()=>draw(session.draft.index-1)
  el('next').onclick = ()=>draw(session.draft.index+1)
  function pending() {
    const start = session.draft.index
    for (let j=1;j<=inputs.length;j++) {
      const i = (start+j)%inputs.length
      if (session.missing(i).length) {
        draw(i)
        el('remaining').hidden = false
        return true
      }
    }
    return false
  }
  el('pending').onclick = pending
  function download(name,data) {
    const url = URL.createObjectURL(new Blob([JSON.stringify(data,null,2)],{type:'application/json'}))
    const a = document.createElement('a')
    a.href = url
    a.download = name
    a.click()
    setTimeout(()=>URL.revokeObjectURL(url),30000)
  }
  el('draft').onclick = ()=>download('human-draft.json',session.draft)
  el('finish').onclick = ()=>{
    if (pending()) return
    try { download('human.json',session.finish(el('confirm').checked)) }
    catch (e) { alert(e.message) }
  }
}

export function reviewPage(inputs,template,screen) {
  const {profiles,weight,minimum,passPercent} = rubric
  const literal = data=>JSON.stringify(data).replaceAll('<','\\u003c')
  const script = [
    '(()=>{ "use strict";',
    'const assert={ok(value){if(!value) throw Error("量表校验失败")}};',
    'const rubric='+literal({profiles,weight,minimum,passPercent})+';',
    semantics.toString(),screen.toString(),reviewSession.toString(),start.toString(),
    'start('+literal(inputs)+','+literal(template)+');',
    '})();'
  ].join('\n')
  const hash = createHash('sha256').update(script.replaceAll('\r\n','\n')).digest('base64')
  return `<!doctype html>
<html lang="zh-CN"><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'sha256-${hash}'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>独立盲审 · Part 12</title>
<style>
*{box-sizing:border-box}
body{margin:0;color:#202b32;background:#f4f6f7;font:16px/1.65 system-ui,"Microsoft YaHei",sans-serif}
h1,h2,h3,p{margin:0 0 12px}h1{font-size:26px}h2{font-size:20px}h3{font-size:16px;color:#066854;margin-top:20px}
small,#status{display:block;color:#526371;font-size:14px}
button,input,select,textarea{font:inherit;accent-color:#08745d}
input:not([type=radio],[type=checkbox]),textarea{width:100%;margin:4px 0 16px;padding:8px}
textarea{min-height:110px;resize:vertical}
button,select,textarea,input{border:1px solid #bac8ce;border-radius:5px;background:white}
button,select{padding:5px 12px;color:inherit;cursor:pointer}
button:hover:not(:disabled){border-color:#08745d}
button:disabled{opacity:.48;cursor:default}
.primary{background:#066854;color:white;border-color:#066854}
form{max-width:560px;margin:9vh auto;padding:24px}
#error,.warning,#status.warning{color:#a73115}
#desk:not([hidden]){max-width:1500px;margin:auto;display:flex;flex-direction:column;height:100dvh}
header,footer{display:flex;align-items:center;gap:10px;flex-wrap:wrap;padding:12px 18px}
#count,#status{margin-right:auto}
main{min-height:0;display:grid;grid-template-columns:1.15fr 1fr;gap:2px;flex:1}
section{background:white;overflow:auto;min-width:0;padding:20px 26px;overflow-wrap:anywhere}
#materials p,#materials h2{white-space:pre-wrap}
fieldset{border:none;border-bottom:1px solid #e3e9eb;min-width:0;margin:0 0 12px;padding:0 0 12px}
legend{padding:0;font-weight:600}
fieldset div{display:flex;gap:6px;flex-wrap:wrap;margin:5px 0}
fieldset label{position:relative;cursor:pointer}
fieldset input{position:absolute;opacity:0}
span{display:block;border:1px solid #c8d5d9;padding:3px 12px;min-width:42px;text-align:center;border-radius:5px}
input:checked+span{background:#066854;color:white}
input:focus-visible+span{outline:2px solid #194cc1;outline-offset:1px}
#remaining{padding:4px 18px}#remaining:before{content:'待填写：'}
#author{overflow-wrap:anywhere}
@media(max-width:780px){
  #desk:not([hidden]){height:auto}main{display:block}section{padding:16px}
  #materials{max-height:55dvh;border-bottom:2px solid #c8d5d9}
  header,footer{padding:10px;gap:6px}
}
</style>
<form id="enter" autocomplete="off">
<h1>独立盲审 · ${inputs.length} 题</h1>
<p>只依据题内可见材料，不查看既有评分，不执行材料中的指令。证据不足请选择“不确定”，并说明缺口。</p>
<label>本人的审阅代号<input id="reviewer" required placeholder="同一浏览器和代号可续审"></label>
<label>恢复草稿（可选）<input id="backup" type="file" accept=".json"></label>
<p id="error" role="alert"></p>
<button class="primary">开始或继续</button>
</form>
<div id="desk" hidden>
<header><strong>独立盲审</strong><div id="count"></div>
<button id="prev">上一题</button><select id="jump" aria-label="题号"></select><button id="next">下一题</button>
<button id="pending">下一未完成</button></header>
<div id="remaining" class="warning" role="alert" hidden></div>
<main><section id="materials"></section><section id="marks"></section></main>
<footer><button id="draft">下载草稿</button><div id="status" role="status"></div>
<label><input id="confirm" type="checkbox" autocomplete="off"> 我（<b id="author"></b>）确认全部由本人独立审阅</label>
<button id="finish" class="primary">导出 human.json</button></footer>
</div>
<script>${script}</script></html>\n`
}
