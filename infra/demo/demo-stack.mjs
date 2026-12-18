import { execFileSync, spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { cpSync, mkdirSync, mkdtempSync, openSync, readdirSync, readFileSync } from 'node:fs'
import { basename, join, resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'
import { localModels, chatEndpoint } from './demo-models.mjs'

// Windows, Node 24, local Docker images and a populated Maven wrapper/cache.
// From the repo root: node infra/demo/demo-stack.mjs --check (or --record).
const mode = process.argv[2]
if (!['--check','--record','--live-once'].includes(mode)) throw Error('Specify --check or --record')

const frontend = resolve(import.meta.dirname, '../../frontend')
const generated = join(import.meta.dirname, '.generated')
mkdirSync(generated, {recursive:true})
const dir = mkdtempSync(join(generated, 'stack-'))
console.log(dir)
const env = Object.fromEntries(['SystemRoot','ComSpec','PATH','PATHEXT','JAVA_HOME','USERPROFILE','APPDATA',
  'LOCALAPPDATA','ProgramFiles','ProgramFiles(x86)','ProgramData','OS','PROCESSOR_ARCHITECTURE']
  .map(k => [k, process.env[k]]).filter(([,v]) => v))
Object.assign(env, {TEMP:dir, TMP:dir})
const containers = []
const docker = (...args) => execFileSync('docker', args, {encoding:'utf8', windowsHide:true, env}).trim()
function run(port, ...args) {
  const id = docker('run','--pull=never','--rm','-d','-p','127.0.0.1::'+port,...args)
  containers.push(id)
  return docker('port',id,port+'').split(':').at(-1)
}
let api, vite, models, chat
try {
  for (const file of ['src','pom.xml','.mvn','mvnw.cmd']) {
    cpSync(resolve(import.meta.dirname,'../../backend',file), join(dir,file), {recursive:true})
  }
  execFileSync('cmd.exe',['/d','/c','mvnw.cmd -o -q -Dmaven.test.skip=true package'],
    {cwd:dir,env,stdio:'inherit',windowsHide:true})
  const jar = readdirSync(join(dir,'target')).find(name => name.endsWith('.jar'))
  const password = randomBytes(18).toString('hex')
  const pg = run(5432,'-e','POSTGRES_USER=demo','-e','POSTGRES_PASSWORD='+password,'readin-postgres:pg17-pgroonga')
  const rabbit = run(5672,'-e','RABBITMQ_DEFAULT_USER=demo','-e','RABBITMQ_DEFAULT_PASS='+password,'rabbitmq:4.1-management')
  const storage = run(8333,'-v',resolve(import.meta.dirname,'../seaweedfs/s3.json')+':/demo.json:ro',
    'chrislusf/seaweedfs:4.56','server','-dir=/data','-s3','-s3.port=8333','-s3.config=/demo.json')
  models = await localModels()
  chat = await chatEndpoint(models,mode==='--live-once',generated)
  const log = openSync(join(dir,'spring.log'),'w')
  api = spawn('java',['-Dfile.encoding=UTF-8','-Djava.io.tmpdir='+dir,'-jar',join(dir,'target',jar)],{
    cwd:dir,windowsHide:true,stdio:['ignore',log,log],
    env:{...env, SERVER_ADDRESS:'127.0.0.1', SERVER_PORT:'0', JWT_SECRET:randomBytes(32).toString('base64'),
      POSTGRES_HOST:'127.0.0.1',POSTGRES_PORT:pg,POSTGRES_DB:'demo',POSTGRES_USER:'demo',POSTGRES_PASSWORD:password,
      RABBITMQ_HOST:'127.0.0.1',RABBITMQ_PORT:rabbit,RABBITMQ_USER:'demo',RABBITMQ_PASSWORD:password,
      S3_ENDPOINT:'http://127.0.0.1:'+storage, MCP_ENABLED:'false',MCP_WEBSEARCH_ENABLED:'false',MCP_TAVILY_ENABLED:'false',
      OPENAI_API_KEY:chat.token,OPENAI_BASE_URL:chat.url,CHAT_MODEL:chat.model,AI_DEEPSEEK_BASE_URL:chat.url,
      EMBEDDING_BASE_URL:models.url,EMBEDDING_API_KEY:models.token,EMBEDDING_MODEL:'demo-hash',
      GRAPH_BACKFILL_ENABLED:'false',RETRIEVAL_DIGEST_LLM_ENABLED:'false',MEMORY_CONSOLIDATION_ENABLED:'false',
      ASSISTANT_TITLE_ENABLED:'false',GRAPH_COMMUNITY_LLM_SUMMARY_ENABLED:'false',SHUTDOWN_PHASE_TIMEOUT:'3s'}
  })
  let port
  for(let n=0;n<180 && api.exitCode===null;n++){
    await delay(500)
    port = readFileSync(join(dir,'spring.log'),'utf8').match(/Tomcat started on port (\d+)/)?.[1]
    if(port) break
  }
  if(!port) throw Error('Check spring.log')
  const {createServer} = await import('../../frontend/node_modules/vite/dist/node/index.js')
  vite = await createServer({root:frontend,envFile:false,cacheDir:join(dir,'vite'),configLoader:'runner',
    server:{host:'127.0.0.1',port:15279,strictPort:true,proxy:{
      '/api':{target:'http://127.0.0.1:'+port},'/storage':{target:'http://127.0.0.1:'+storage}}}})
  await vite.listen()
  const url = vite.resolvedUrls.local[0]
  console.log('Ready:',url,'Spring:',port)
  const modelLabel = chat===models ? '本机规则模型替身' : '官方 '+chat.model
  const session = JSON.stringify({url,pg:containers[0],modelLabel})
  const runner = spawn(process.execPath,[join(import.meta.dirname,'demo-browser.mjs'),basename(dir),mode],
    {env:{...env,DEMO_SESSION:session},windowsHide:true,stdio:'inherit'})
  const [code] = await once(runner,'exit')
  if(code!==0) throw Error('Browser check failed')
} finally {
  if(api && api.exitCode===null) {
    api.kill()
    await once(api,'exit')
  }
  if(chat!==models) chat?.close()
  models?.close()
  await vite?.close()
  if(containers.length) docker('rm','-fv',...containers)
}
