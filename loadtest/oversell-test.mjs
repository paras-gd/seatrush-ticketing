// Oversell load test.
// Creates an event with a small number of seats, then fires many concurrent buyers at it
// (each also "double-clicks" the pay button) and verifies that no seat is ever sold twice.
//
// Usage:  node loadtest/oversell-test.mjs [--users 500] [--rows 10] [--cols 10] [--waiting-room] [--base http://localhost:8080]
import { performance } from 'node:perf_hooks'

const arg = (name, def) => {
  const i = process.argv.indexOf(`--${name}`)
  if (i === -1) return def
  const v = process.argv[i + 1]
  return v === undefined || v.startsWith('--') ? true : v
}
const BASE = arg('base', 'http://localhost:8080')
const USERS = +arg('users', 500)
const ROWS = +arg('rows', 10)
const COLS = +arg('cols', 10)
const WAITING = arg('waiting-room', false) === true
const SEATS = ROWS * COLS
const PER_ORDER = 2

const sleep = ms => new Promise(r => setTimeout(r, ms))
const lat = { hold: [], pay: [] }
let netErrors = 0

async function call(path, { method, body, token, headers = {} } = {}) {
  const h = { Connection: 'close', ...headers }
  if (token) h.Authorization = `Bearer ${token}`
  if (body !== undefined) h['Content-Type'] = 'application/json'
  const t0 = performance.now()
  let res
  for (let attempt = 0; ; attempt++) {
    try {
      res = await fetch(BASE + path, { method: method || (body !== undefined ? 'POST' : 'GET'), headers: h, body: body !== undefined ? JSON.stringify(body) : undefined })
      break
    } catch (e) {
      // connection never established / reset: only safe to retry reads and registration
      if (attempt < 3 && (!body || path.startsWith('/api/auth/'))) { await sleep(100 * (attempt + 1)); continue }
      netErrors++
      return { status: 0, json: null, ms: performance.now() - t0 }
    }
  }
  let json = null
  try { json = await res.json() } catch {}
  return { status: res.status, json, ms: performance.now() - t0 }
}

async function pool(items, size, fn) {
  const out = new Array(items.length)
  let i = 0
  await Promise.all(Array.from({ length: size }, async () => {
    while (i < items.length) { const k = i++; out[k] = await fn(items[k], k) }
  }))
  return out
}

const pct = (arr, p) => { if (!arr.length) return 0; const s = [...arr].sort((a, b) => a - b); return s[Math.min(s.length - 1, Math.floor(s.length * p))] }

console.log(`\n== Oversell test: ${USERS} buyers, ${SEATS} seats, ${PER_ORDER} seats/order${WAITING ? ', waiting room ON' : ''}\n`)

// 1. organiser creates the event
const org = await call('/api/auth/login', { body: { email: 'organiser@demo.com', password: 'password123' } })
if (org.status !== 200) { console.error('Cannot log in as organiser - is the stack running?', org.status, org.json); process.exit(1) }
const ev = await call('/api/organiser/events', {
  token: org.json.token,
  body: { name: `Load test ${new Date().toISOString()}`, venue: 'Test Arena', description: 'load test', startsAt: new Date(Date.now() + 864e5).toISOString(), rows: ROWS, seatsPerRow: COLS, priceCents: 1000, waitingRoom: WAITING },
})
if (ev.status !== 200) { console.error('event creation failed', ev.status, ev.json); process.exit(1) }
const eventId = ev.json.id
const seatRes = await call(`/api/events/${eventId}/seats`)
const seatIds = seatRes.json.map(s => s.id)
console.log(`event ${eventId} with ${seatIds.length} seats`)

// 2. register buyers
const stamp = Date.now()
const users = await pool(Array.from({ length: USERS }, (_, i) => i), 25, async i => {
  const r = await call('/api/auth/register', { body: { email: `lt${stamp}_${i}@test.com`, password: 'password123', name: `Buyer ${i}` } })
  if (r.status !== 200) throw new Error(`register failed ${r.status} ${JSON.stringify(r.json)}`)
  return r.json.token
})
console.log(`registered ${users.length} buyers`)

// 3. everybody storms the same seats at the same moment
const stats = { holdOk: 0, holdConflict: 0, holdOther: 0, paid: 0, declined: 0, payOther: 0, doubleClickMismatch: 0 }
const sold = [] // seat ids each confirmed buyer believes they own
const t0 = performance.now()

async function buyer(token, idx) {
  if (WAITING) {
    await call(`/api/events/${eventId}/waiting-room/join`, { method: 'POST', token, body: {} })
    for (let n = 0; n < 600; n++) {
      const s = await call(`/api/events/${eventId}/waiting-room/status`, { token })
      if (s.json?.state === 'ADMITTED') break
      await sleep(500)
    }
  }
  // pick random seats (heavy overlap on purpose)
  const pick = new Set()
  while (pick.size < PER_ORDER) pick.add(seatIds[Math.floor(Math.random() * seatIds.length)])
  const h = await call('/api/holds', { token, body: { eventId, seatIds: [...pick] } })
  lat.hold.push(h.ms)
  if (h.status === 409) { stats.holdConflict++; if (WAITING) await call(`/api/events/${eventId}/waiting-room/leave`, { method: 'POST', token, body: {} }); return }
  if (h.status !== 200) { stats.holdOther++; console.log('hold unexpected', h.status, JSON.stringify(h.json)); return }
  stats.holdOk++

  // double-click on "Pay": two simultaneous requests with the SAME idempotency key
  const key = `k-${stamp}-${idx}`
  const pay = () => call('/api/checkout', { token, body: { holdId: h.json.id, paymentToken: 'tok_visa' }, headers: { 'Idempotency-Key': key } })
  const [a, b] = await Promise.all([pay(), pay()])
  lat.pay.push(a.ms)
  const ok = [a, b].filter(x => x.status === 200 && x.json?.status === 'CONFIRMED')
  if (ok.length === 0) { stats.payOther++; return }
  if (ok.length === 2 && a.json.bookingId !== b.json.bookingId) stats.doubleClickMismatch++
  stats.paid++
  sold.push(...ok[0].json.tickets.map(t => t.id), ...[]) // ticket ids
  ok[0].seatIdsOwned = [...pick]
  allSeatClaims.push([...pick])
}
const allSeatClaims = []
await Promise.all(users.map((tok, i) => buyer(tok, i)))
const elapsed = (performance.now() - t0) / 1000

// 4. verify
const claimed = allSeatClaims.flat()
const dupClaims = claimed.length - new Set(claimed).size
await sleep(2500)
const after = await call(`/api/events/${eventId}/seats`)
const soldSeats = after.json.filter(s => s.status === 'SOLD').length
const dash = await call(`/api/organiser/events/${eventId}/dashboard`, { token: org.json.token })

console.log('\n== Results')
console.log(`elapsed                : ${elapsed.toFixed(1)} s`)
console.log(`holds ok / conflict    : ${stats.holdOk} / ${stats.holdConflict} (other: ${stats.holdOther})`)
console.log(`payments confirmed     : ${stats.paid}   (other: ${stats.payOther})`)
console.log(`network errors        : ${netErrors}`)
console.log(`double-click mismatch  : ${stats.doubleClickMismatch}   <- must be 0 (same booking returned both times)`)
console.log(`hold latency ms p50/p95: ${pct(lat.hold, .5).toFixed(0)} / ${pct(lat.hold, .95).toFixed(0)}`)
console.log(`pay  latency ms p50/p95: ${pct(lat.pay, .5).toFixed(0)} / ${pct(lat.pay, .95).toFixed(0)}`)
console.log(`seats SOLD per DB view : ${soldSeats} of ${SEATS}`)
console.log(`dashboard sold         : ${dash.json?.seats?.sold}`)
console.log(`seats claimed by buyers: ${claimed.length} (duplicates: ${dupClaims})   <- must be 0`)

const oversold = dupClaims > 0 || soldSeats > SEATS || soldSeats !== claimed.length || stats.doubleClickMismatch > 0
console.log(oversold ? '\n❌ FAIL: inconsistency detected' : '\n✅ PASS: zero oversold seats, no double bookings')
process.exit(oversold ? 1 : 0)
