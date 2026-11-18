// Failure-scenario tests. Requires the stack to be running with a SHORT hold TTL:
//   HOLD_TTL_SECONDS=8 docker compose up -d backend
// Usage: node loadtest/resilience-test.mjs
import { execSync } from 'node:child_process'

const BASE = 'http://localhost:8080'
const sleep = ms => new Promise(r => setTimeout(r, ms))
async function call(path, { method, body, token, headers = {} } = {}) {
  const h = { ...headers }
  if (token) h.Authorization = `Bearer ${token}`
  if (body !== undefined) h['Content-Type'] = 'application/json'
  const res = await fetch(BASE + path, { method: method || (body !== undefined ? 'POST' : 'GET'), headers: h, body: body !== undefined ? JSON.stringify(body) : undefined })
  let json = null
  try { json = await res.json() } catch {}
  return { status: res.status, json }
}
const sql = q => execSync(`docker compose exec -T postgres psql -U ticketing -d ticketing -tA -c "${q}"`).toString().trim()
let failed = 0
const check = (name, ok, extra = '') => { console.log(`${ok ? 'PASS' : 'FAIL'}  ${name} ${extra}`); if (!ok) failed++ }

const org = (await call('/api/auth/login', { body: { email: 'organiser@demo.com', password: 'password123' } })).json.token
const stamp = Date.now()
const reg = async n => (await call('/api/auth/register', { body: { email: `r${stamp}${n}@t.com`, password: 'password123', name: `R${n}` } })).json.token
const ev = (await call('/api/organiser/events', { token: org, body: { name: 'Resilience test', venue: 'x', startsAt: new Date(Date.now() + 864e5).toISOString(), rows: 2, seatsPerRow: 5, priceCents: 1000, waitingRoom: false } })).json
const seats = (await call(`/api/events/${ev.id}/seats`)).json
const statusOf = async id => (await call(`/api/events/${ev.id}/seats`)).json.find(s => s.id === id).status
const [alice, bob] = [await reg(1), await reg(2)]

// 1. two users race for the same seat -> exactly one wins
const seat = seats[0].id
const [a, b] = await Promise.all([
  call('/api/holds', { token: alice, body: { eventId: ev.id, seatIds: [seat] } }),
  call('/api/holds', { token: bob, body: { eventId: ev.id, seatIds: [seat] } }),
])
const codes = [a.status, b.status].sort()
check('two users race for one seat: one 200, one 409', codes[0] === 200 && codes[1] === 409, `(${codes})`)
const winner = a.status === 200 ? a : b
const winnerTok = a.status === 200 ? alice : bob

// 2. second hold by same user on same event is rejected
const dup = await call('/api/holds', { token: winnerTok, body: { eventId: ev.id, seatIds: [seats[1].id] } })
check('second live hold by same user is rejected', dup.status === 409 && dup.json.error === 'ALREADY_HAS_HOLD', `(${dup.status})`)

// 3. hold expires and seat becomes available again
console.log('waiting for hold to expire (needs HOLD_TTL_SECONDS=8)...')
await sleep(13000)
check('expired hold frees the seat', (await statusOf(seat)) === 'AVAILABLE')
check('hold row marked EXPIRED', sql(`select status from holds where id='${winner.json.id}'`) === 'EXPIRED')
const late = await call('/api/checkout', { token: winnerTok, body: { holdId: winner.json.id, paymentToken: 'tok_visa' }, headers: { 'Idempotency-Key': 'late-' + stamp } })
check('checkout on expired hold is refused', late.status === 409, `(${late.status} ${late.json?.error})`)

// 4. idempotent replay returns the same booking
const h = await call('/api/holds', { token: bob, body: { eventId: ev.id, seatIds: [seats[2].id] } })
const key = 'idem-' + stamp
const pay = () => call('/api/checkout', { token: bob, body: { holdId: h.json.id, paymentToken: 'tok_visa' }, headers: { 'Idempotency-Key': key } })
const p1 = await pay(), p2 = await pay()
check('idempotent replay returns same booking', p1.json.bookingId && p1.json.bookingId === p2.json.bookingId && p2.json.replayed === true)
check('only one ticket exists for that seat', sql(`select count(*) from tickets where seat_id='${seats[2].id}'`) === '1')
const reuse = await call('/api/checkout', { token: bob, body: { holdId: '00000000-0000-0000-0000-000000000001', paymentToken: 'tok_visa' }, headers: { 'Idempotency-Key': key } })
check('same key with different hold is rejected', reuse.status === 422, `(${reuse.status})`)

// 5. Kafka outage: bookings still succeed, outbox drains after Kafka returns
console.log('stopping Kafka...')
execSync('docker compose stop kafka', { stdio: 'ignore' })
const carol = await reg(3)
const h2 = await call('/api/holds', { token: carol, body: { eventId: ev.id, seatIds: [seats[3].id] } })
const p3 = await call('/api/checkout', { token: carol, body: { holdId: h2.json.id, paymentToken: 'tok_visa' }, headers: { 'Idempotency-Key': 'k3-' + stamp } })
check('booking succeeds while Kafka is down', p3.status === 200 && p3.json.status === 'CONFIRMED', `(${p3.status})`)
await sleep(2000)
const pending = +sql('select count(*) from outbox where not published')
check('events wait safely in the outbox', pending > 0, `(${pending} pending)`)
console.log('starting Kafka...')
execSync('docker compose start kafka', { stdio: 'ignore' })
let drained = false
for (let i = 0; i < 40 && !drained; i++) { await sleep(3000); drained = sql('select count(*) from outbox where not published') === '0' }
check('outbox drains after Kafka returns', drained)
await sleep(3000)
check('audit log caught up (no lost events)', sql('select (select count(*) from outbox)=(select count(*) from audit_log)') === 't')

console.log(failed ? `\n${failed} check(s) FAILED` : '\nAll resilience checks passed')
process.exit(failed ? 1 : 0)
