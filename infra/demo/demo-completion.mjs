// OpenAI-compatible fixture only. Spring owns the agent stream, tools, scope and citations.
const facts = [
  ['东侧的门', '夜班管理员林舟总在九点差五分打开东侧的门'],
  ['第一行字', '林舟没有说话，只在那页夹了一枚红色书签'],
  ['半年后', '书签的边缘已经磨白了'],
  ['购入日期', '蓝布封面的登记簿']
]

function plan({question, history}) {
  const follow = question.includes('第一行字') && history.some(m=>m.content.includes('林舟'))
  const standalone = follow ? question.replace('他','林舟') : question
  const queries = question.includes('购入日期') ? ['登记簿的封面','登记簿的购入日期'] : [standalone]
  return {standalone, subjects:follow?['林舟']:[], anchor:follow?'写下第一行字':'',
    relation:follow?'AFTER':'DIRECT', affected:follow?'林舟':'', exclude:follow?'打开东侧的门':'',
    needs:queries.map(query=>({aspect:query, query, alternate:''}))}
}

function extract(prompt) {
  const frame = JSON.parse(prompt.match(/<frame [^>]*>(.*?)<\/frame>/s)[1])
  const sentences = JSON.parse(prompt.match(/<sentences [^>]*>(.*?)<\/sentences>/s)[1])
  const text = facts.find(([key])=>frame.original.includes(key))?.[1]
  const id = Object.keys(sentences).find(k=>sentences[k].includes(text))
  if(!id) return {status:'INSUFFICIENT',claims:[]}
  return {status:frame.needs.length>1?'PARTIAL':'SUPPORTED', claims:[{need:1,kind:'FACT',text,ids:[id]}]}
}

function answer({messages,tools}) {
  const prompt = messages.at(-1).content
  if(tools?.length) {
    if(messages.some(m=>m.role==='tool')) return {content:'批注草稿已准备好，请确认。'}
    const args = {mode:'SAVE_ANNOTATION',content:'半年过去，我还认得自己的字，却想不起当时为什么要问。磨白的书签替我记住了这段时间。'}
    return {content:null,tool_calls:[{id:'call_note',type:'function',
      function:{name:'propose_note_or_reflection',arguments:JSON.stringify(args)}}]}
  }
  if(prompt.includes('<sentences ')) return {content:JSON.stringify(extract(prompt))}
  if(prompt.includes('批注') && prompt.includes('书签')) return {content:'已整理成一条批注草稿，等你确认后再保存。'}
  let data
  try { data = JSON.parse(prompt) } catch { return {content:'{}'} }
  if(data.checks) {
    const checks = data.checks.map(({index,claim,sentences})=>{
      const grounded = sentences.some(s=>s.includes(claim))
      const relevant = facts.some(([key,t])=>data.question.original.includes(key) && claim===t)
      const check = {index,grounded,safe:grounded,relevant,complete:true}
      if(data.question.relation==='AFTER') {
        const match = sentences.join('\n').match(/(林舟)没有说话，只在那页(夹了一枚红色书签)/)
        Object.assign(check,{participant:match?.[1]??'',event:match?.[2]??'',ordered:!!match && relevant})
      }
      return check
    })
    return {content:JSON.stringify({checks})}
  }
  if(data.groups) return {content:JSON.stringify({missing:data.question.needs.length>1?[{need:2,query:'登记簿 买入 时间'}]:[]})}
  if(data.history && data.question) return {content:JSON.stringify(plan(data))}
  return {content:'{}'}
}

export async function respond(body,res) {
  const message = {role:'assistant',...answer(body)}
  const meta = {model:body.model,id:'chatcmpl-local',created:Math.floor(Date.now()/1000)}
  const choice = {index:0,finish_reason:message.tool_calls?'tool_calls':'stop'}
  if(!body.stream) return res.writeHead(200,{'content-type':'application/json'}).end(
    JSON.stringify({...meta,object:'chat.completion',choices:[{...choice,message}]}))
  res.writeHead(200,{'content-type':'text/event-stream'})
  const chunk = (delta,finish_reason)=>res.write('data: '+JSON.stringify({...meta,object:'chat.completion.chunk',
    choices:[{index:0,finish_reason,delta}]})+'\n\n')
  chunk(message,null)
  chunk({},'stop')
  res.end('data: [DONE]\n\n')
}
