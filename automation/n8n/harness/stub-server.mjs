import http from 'node:http'
const clientId = 'synthetic-client'
const clientSecret = 'synthetic-secret'
let tokenNumber = 0
const events = []
const reminders = []
function json(res, status, body) { res.writeHead(status, {'content-type':'application/json'}); res.end(JSON.stringify(body)) }
function body(req) { return new Promise((resolve, reject) => { let data=''; req.on('data', c => data += c); req.on('end', () => { try { resolve(data ? JSON.parse(data) : {}) } catch (e) { reject(e) } }) }) }
const server = http.createServer(async (req, res) => {
  try {
    if (req.method === 'POST' && req.url === '/internal/v1/auth/service-token') {
      if (req.headers['x-service-client-id'] !== clientId || req.headers['x-service-client-secret'] !== clientSecret) return json(res, 401, {error:'invalid_client'})
      tokenNumber += 1; return json(res, 200, {accessToken:`synthetic-token-${tokenNumber}`, expiresAt:'2099-01-01T00:00:00Z'})
    }
    if (req.method === 'POST' && req.url === '/internal/v1/notifications/events') {
      if (!String(req.headers.authorization || '').startsWith('Bearer synthetic-token-')) return json(res, 401, {error:'invalid_token'})
      const value = await body(req); const keys = Object.keys(value).sort().join(',')
      if (keys !== 'body,channel,idempotencyKey,recipientId,title,type') return json(res, 400, {error:'invalid_create_request'})
      events.push(value); return json(res, 202, {accepted:true, duplicate:events.some((item, i) => i < events.length - 1 && item.idempotencyKey === value.idempotencyKey)})
    }
    if (req.method === 'POST' && req.url === '/internal/v1/notifications/reminders/process') {
      if (!String(req.headers.authorization || '').startsWith('Bearer synthetic-token-')) return json(res, 401, {error:'invalid_token'})
      reminders.push(Date.now()); return json(res, 200, {processed:0})
    }
    if (req.method === 'GET' && req.url === '/state') return json(res, 200, {tokenNumber, events, reminders})
    json(res, 404, {error:'not_found'})
  } catch { json(res, 400, {error:'invalid_json'}) }
})
server.listen(0, '0.0.0.0', () => console.log(JSON.stringify({port:server.address().port})))
