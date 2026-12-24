import { createServer } from 'node:http'
import { timingSafeEqual } from 'node:crypto'
import { spawn } from 'node:child_process'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { createInterface } from 'node:readline'

const collector = fileURLToPath(new URL('./collect.mjs', import.meta.url))

function run(suffix, day, signal, history, input) {
  return new Promise((resolve, reject) => {
    const env = { ...process.env }
    delete env.ACGO_WORKER_TOKEN
    const args = [collector, suffix, day]
    if (history) args.push(history.through, history.target)
    const child = spawn(process.execPath, args, { stdio: ['pipe', 'pipe', 'ignore'], env })
    child.stdin.on('error', () => {})
    child.stdin.end(input)
    let result
    const output = createInterface({ input: child.stdout })
    output.on('line', line => {
      try { result = JSON.parse(line) } catch { result = undefined }
      if (history && (result?.member || result?.roster)) history.emit(result)
    })
    const stop = () => child.kill()
    signal.addEventListener('abort', stop, { once: true })
    child.on('error', reject)
    child.on('close', code => {
      signal.removeEventListener('abort', stop)
      if (result?.error || (code === 0 && (history ? result?.done : (result?.groups || result?.batch || result?.papers)))) resolve(result)
      else reject(Error('collector ended'))
    })
  })
}

export function createWorker(token, collect = run) {
  if (!token || token.length < 32) throw Error('请配置独立的 ACGO_WORKER_TOKEN，至少 32 个字符')
  const auth = Buffer.from('Bearer ' + token)
  let busy = false
  return createServer(async (req, res) => {
    function send(status, data) {
      if (res.destroyed) return
      res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' })
      res.end(JSON.stringify(data))
    }
    if (req.method === 'GET' && req.url === '/health') return send(200, { service: 'cppkid-acgo', busy })
    const header = Buffer.from(req.headers.authorization || '')
    if (header.length !== auth.length || !timingSafeEqual(auth, header)) return send(401, {})
    const match = /^\/collect\/([1-9]\d{0,23}~\d{1,24}(?:,\d{1,24})*)\/(\d{4}-\d{2}-\d{2})$/.exec(req.url)
    const year = /^\/history\/([1-9]\d{0,23}~(?:all|\d{1,24}))\/(\d{4}-\d{2}-\d{2})\/(\d{4}-\d{2}-\d{2})\/(all|roster|[1-9]\d{0,23})$/.exec(req.url)
    const papers = /^\/papers\/([1-9]\d{0,23}~\d{1,24})$/.exec(req.url)
    const inspect = /^\/inspect\/([1-9]\d{0,23})$/.exec(req.url)
    if (req.method !== 'POST' || !(year || match || inspect || papers)) return send(400, {})
    const [, suffix, day] = year || match || (papers ? ['', papers[1], 'papers'] : ['', inspect[1] + '~inspect', 'inspect'])
    if (busy) return send(409, { error: '采集服务忙，请稍后再试' })
    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(), 240 * 60 * 1000)
    res.on('close', () => { if (!res.writableEnded) controller.abort() })
    const emit = data => { if (!res.destroyed) res.write(JSON.stringify(data) + '\n') }
    function finish(status, data) {
      if (!year) return send(status, data)
      emit(data)
      res.end()
    }
    busy = true
    try {
      if (year) {
        res.writeHead(200, { 'Content-Type': 'application/x-ndjson', 'Cache-Control': 'no-store' })
        res.flushHeaders()
      }
      const chunks = []
      let length = 0
      for await (const chunk of req) {
        length += chunk.length
        if (length > 64 * 1024 * 1024) return finish(413, { error: '历史缓存过大' })
        chunks.push(chunk)
      }
      if (controller.signal.aborted) throw Error('aborted')
      const data = await collect(suffix, day, controller.signal, year ? { through: year[3], target: year[4], emit } : undefined, Buffer.concat(chunks))
      finish(200, data)
    } catch {
      finish(503, { error: '采集超时或进程异常，请检查采集服务' })
    } finally {
      clearTimeout(timer)
      busy = false
    }
  })
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.ACGO_WORKER_PORT || 18766)
  createWorker(process.env.ACGO_WORKER_TOKEN).listen(port, '127.0.0.1', () => {
    console.log('ACGO worker listening on 127.0.0.1:' + port)
  })
}
