import { createServer } from 'node:https'
import { randomBytes, timingSafeEqual } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { pathToFileURL } from 'node:url'
import { performance } from 'node:perf_hooks'
import assert from 'node:assert/strict'

const MAX_IMAGE = 8192
const TTL_MS = 120_000
const MAX_ITEMS = 48
const MAX_DOWNLOADS = 3
const ID = /^[A-Za-z0-9_-]{32}$/
const KEY = /^[A-Za-z0-9_-]{32,128}$/

export function makeVault(clock = () => performance.now()) {
  const rows = new Map()
  function remove(id) {
    const row = rows.get(id)
    if (row) row.data.fill(0)
    rows.delete(id)
  }
  function prune(now = clock()) {
    for (const [id, row] of rows) if (now >= row.expires) remove(id)
  }
  return {
    add(bytes) {
      if (bytes.length < 32 || bytes.length > MAX_IMAGE || bytes[0] !== 255 ||
          bytes[1] !== 216 || bytes.at(-2) !== 255 || bytes.at(-1) !== 217) return null
      prune()
      while (rows.size >= MAX_ITEMS) remove(rows.keys().next().value)
      let id
      do { id = randomBytes(24).toString('base64url') } while (rows.has(id))
      rows.set(id, { data: Buffer.from(bytes), expires: clock() + TTL_MS, remaining: MAX_DOWNLOADS })
      return id
    },
    get(id) {
      if (!ID.test(id)) return null
      prune()
      const row = rows.get(id)
      if (!row) return null
      const data = Buffer.from(row.data)
      if (--row.remaining <= 0) remove(id)
      return data
    },
    prune
  }
}

function authorized(key, header) {
  if (typeof header !== 'string' || !header.startsWith('Bearer ')) return false
  const a = Buffer.from(key)
  const b = Buffer.from(header.slice(7))
  try { return a.length === b.length && timingSafeEqual(a, b) }
  finally { a.fill(0); b.fill(0) }
}

function send(res, status, body = '', contentType = 'text/plain; charset=utf-8') {
  const bytes = Buffer.isBuffer(body) ? body : Buffer.from(body)
  res.writeHead(status, {
    'Content-Type': contentType, 'Content-Length': bytes.length,
    'Cache-Control': 'private, no-store, max-age=0', 'Referrer-Policy': 'no-referrer',
    'X-Content-Type-Options': 'nosniff', 'Connection': 'close'
  })
  res.end(bytes)
}

async function readImage(req, declared) {
  let len = 0
  const chunks = []
  for await (const chunk of req) {
    len += chunk.length
    if (len > declared || len > MAX_IMAGE) return null
    chunks.push(chunk)
  }
  return len === declared ? Buffer.concat(chunks) : null
}

export function makeHandler(key, vault) {
  if (!KEY.test(key)) throw new Error('Configure a separate random upload key.')
  return async (req, res) => {
    // Neither URL, request headers, media, bytes, nor sender metadata are logged.
    try {
      if (req.url === '/v1/icons' && req.method === 'POST') {
        if (!authorized(key, req.headers.authorization)) {
          send(res, 401); return
        }
        const declared = Number(req.headers['content-length'])
        if (req.headers['content-type'] !== 'image/jpeg' || !Number.isSafeInteger(declared) ||
            declared < 32 || declared > MAX_IMAGE) {
          send(res, 400); return
        }
        const bytes = await readImage(req, declared)
        if (!bytes) { send(res, 400); return }
        const id = vault.add(bytes)
        bytes.fill(0)
        if (!id) { send(res, 400); return }
        send(res, 201, JSON.stringify({ id }), 'application/json; charset=utf-8')
        return
      }
      if (req.method === 'GET' && req.url.startsWith('/v1/icons/')) {
        const bytes = vault.get(req.url.slice('/v1/icons/'.length))
        if (!bytes) { send(res, 404); return }
        send(res, 200, bytes, 'image/jpeg')
        res.once('finish', () => bytes.fill(0))
        return
      }
      send(res, 404)
    } catch {
      if (!res.headersSent) send(res, 500)
      else res.destroy()
    }
  }
}

async function selfTest() {
  const key = 'synthetic-fixture-upload-key-0123456789'
  let now = 0
  const vault = makeVault(() => now)
  const handler = makeHandler(key, vault)
  const jpeg = Buffer.alloc(48, 7)
  jpeg.set([255,216],0); jpeg.set([255,217],46)
  const ask = async (method, url, headers, body = Buffer.alloc(0)) => {
    const req = {
      method, url, headers, async *[Symbol.asyncIterator]() { yield body }
    }
    const result = {}
    const res = {
      writeHead(status, fields) { result.status = status; result.fields = fields; this.headersSent = true },
      end(bytes) { result.body = Buffer.from(bytes) },
      once(event, cb) { if (event === 'finish') cb() }
    }
    await handler(req, res)
    return result
  }
  assert.equal((await ask('POST','/v1/icons',{})).status,401)
  assert.equal((await ask('GET','/v1/icons/not-a-token',{})).status,404)
  const headers = { authorization:'Bearer '+key, 'content-type':'image/jpeg','content-length':String(jpeg.length) }
  assert.equal((await ask('POST','/v1/icons',{...headers,'content-length':'9000'},jpeg)).status,400)
  const next = await ask('POST','/v1/icons',headers,jpeg)
  assert.equal(next.status,201)
  const { id } = JSON.parse(next.body.toString())
  assert.match(id,ID)
  const url = '/v1/icons/'+id
  assert.equal((await ask('GET',url+'?leak=0',{})).status,404)
  for(let attempt=0;attempt<3;attempt++) {
    const got = await ask('GET',url,{})
    assert.deepEqual(got.body,jpeg)
    assert.equal(got.status,200)
    assert.equal(got.fields['Cache-Control'],'private, no-store, max-age=0')
  }
  assert.equal((await ask('GET',url,{})).status,404)
  const second = await ask('POST','/v1/icons',headers,jpeg)
  now += TTL_MS
  assert.equal((await ask('GET','/v1/icons/'+JSON.parse(second.body.toString()).id,{})).status,404)
  console.log('Synthetic in-process avatar checks passed: upload authorization, size and type checks, opaque ID, exact path, no-store, bounded downloads, expiry. No listener opened.')
}

const isCli = process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href
if (isCli) {
  if (process.argv.includes('--self-test')) await selfTest()
  else {
    const wanted = process.env.QR_AVATAR_BIND || '127.0.0.1'
    const local = wanted === '127.0.0.1' || wanted === '::1'
    const octets = wanted.split('.').map(Number)
    const privateLAN = /^\d+\.\d+\.\d+\.\d+$/.test(wanted) && octets.every(n => n >= 0 && n <= 255) &&
      (octets[0] === 10 || octets[0] === 192 && octets[1] === 168 || octets[0] === 172 && octets[1] >=16 && octets[1] <=31)
    if (!local && !(process.env.QR_AVATAR_ALLOW_LAN === 'yes' && privateLAN))
      throw new Error('Only loopback or an explicitly enabled private LAN IP is supported.')
    const port = Number(process.env.QR_AVATAR_PORT || '8443')
    if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid port.')
    const upload = process.env.QR_AVATAR_UPLOAD_KEY || ''
    if (!KEY.test(upload)) throw new Error('Set a distinct random QR_AVATAR_UPLOAD_KEY (do not reuse a Bark key).')
    const vault = makeVault()
    const tls = {
      key: readFileSync(process.env.QR_AVATAR_TLS_KEY_FILE || ''),
      cert: readFileSync(process.env.QR_AVATAR_TLS_CERT_FILE || ''),
      minVersion: 'TLSv1.2', maxHeaderSize: 4096
    }
    const server = createServer(tls, makeHandler(upload, vault))
    server.headersTimeout = 1500
    server.requestTimeout = 2500
    server.keepAliveTimeout = 500
    server.maxConnections = 24
    setInterval(() => vault.prune(), 5000).unref()
    server.on('error', () => { console.error('Avatar service could not listen. Verify TLS and the chosen local port.'); process.exitCode = 1 })
    server.listen(port, wanted, () => console.log('Owner-managed avatar endpoint ready on the explicitly selected address.'))
  }
}

