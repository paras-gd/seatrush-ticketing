import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api, ApiError, EventInfo, Hold, Seat, WrStatus, getToken, money, uuid } from '../api'
import { useAuth } from '../auth'
import { reasonText, whenOf } from '../format'
import SeatMap from '../components/SeatMap'

const fmt = (s: number) => `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
const reducedMotion = () => window.matchMedia?.('(prefers-reduced-motion: reduce)').matches

function Leaders({ rows }: { rows: { id: string; label: string; note: string; price: number }[] }) {
  return (
    <ul className="leaders">
      {rows.map(r => (
        <li key={r.id}>
          <span>{r.label} <em>{r.note}</em></span>
          <span className="dots" aria-hidden="true" />
          <b>{money(r.price)}</b>
        </li>
      ))}
    </ul>
  )
}

export default function EventDetail() {
  const { id } = useParams()
  const { user } = useAuth()
  const nav = useNavigate()

  const [event, setEvent] = useState<EventInfo | null>(null)
  const [seats, setSeats] = useState<Seat[]>([])
  const [selected, setSelected] = useState<Set<string>>(new Set())
  const [hold, setHold] = useState<Hold | null>(null)
  const [deadline, setDeadline] = useState(0)
  const [left, setLeft] = useState(0)
  const [holdTotal, setHoldTotal] = useState(1)
  const [wr, setWr] = useState<WrStatus | null>(null)
  const [msg, setMsg] = useState<{ kind: 'err' | 'ok'; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const [declined, setDeclined] = useState(false)
  const [torn, setTorn] = useState(false)
  const idemKey = useRef('')

  const loadSeats = useCallback(() => api<Seat[]>(`/events/${id}/seats`).then(setSeats).catch(() => {}), [id])

  // initial load + periodic safety refresh
  useEffect(() => {
    api<EventInfo>(`/events/${id}`).then(setEvent).catch(e => setMsg({ kind: 'err', text: e.message }))
    loadSeats()
    const t = setInterval(loadSeats, 15000)
    return () => clearInterval(t)
  }, [id, loadSeats])

  // live seat updates (Server-Sent Events fed by Kafka)
  useEffect(() => {
    const es = new EventSource(`/api/events/${id}/stream`)
    // the browser reconnects SSE automatically after a network/server blip; re-sync the map when it does
    es.onopen = () => { loadSeats() }
    es.addEventListener('seats', (ev: MessageEvent) => {
      const { seatIds, status } = JSON.parse(ev.data) as { seatIds: string[]; status: Seat['status'] }
      const set = new Set(seatIds)
      setSeats(prev => prev.map(s => (set.has(s.id) ? { ...s, status } : s)))
      setSelected(prev => {
        if (status === 'AVAILABLE') return prev
        const next = new Set(prev)
        seatIds.forEach(x => next.delete(x))
        return next
      })
    })
    return () => es.close()
  }, [id, loadSeats])

  // free the admission slot when the shopper walks away without holding anything
  const leaveState = useRef({ admitted: false, holding: false })
  useEffect(() => {
    leaveState.current = { admitted: wr?.state === 'ADMITTED', holding: !!hold }
  }, [wr, hold])
  useEffect(() => {
    const leave = () => {
      const s = leaveState.current
      const token = getToken()
      if (s.admitted && !s.holding && token) {
        fetch(`/api/events/${id}/waiting-room/leave`, {
          method: 'POST', keepalive: true, body: '{}',
          headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
        }).catch(() => {})
      }
    }
    window.addEventListener('pagehide', leave)
    return () => { window.removeEventListener('pagehide', leave); leave() }
  }, [id])

  const leaveQueue = async () => {
    try { await api(`/events/${id}/waiting-room/leave`, { method: 'POST', body: {} }); setWr({ state: 'NOT_IN_QUEUE' }); setSelected(new Set()) }
    catch (e: any) { setMsg({ kind: 'err', text: e.message }) }
  }

  const adopt = (h: Hold | null) => {
    setHold(h)
    setDeclined(false)
    if (h) {
      setDeadline(Date.now() + h.secondsLeft * 1000)
      setLeft(h.secondsLeft)
      setHoldTotal(Math.max(h.secondsLeft, 1))
      if (!idemKey.current) idemKey.current = uuid()
    } else {
      idemKey.current = ''
    }
  }

  // restore an existing hold after a refresh
  useEffect(() => {
    if (!user) return
    api<{ hold: Hold | null }>(`/holds/active?eventId=${id}`).then(r => adopt(r.hold)).catch(() => {})
  }, [id, user])

  // waiting room status
  useEffect(() => {
    if (!user || !event?.waitingRoom) return
    let stop = false
    const poll = () => api<WrStatus>(`/events/${id}/waiting-room/status`).then(s => { if (!stop) setWr(s) }).catch(() => {})
    poll()
    const t = setInterval(poll, 1500)
    return () => { stop = true; clearInterval(t) }
  }, [id, user, event?.waitingRoom])

  // hold countdown
  useEffect(() => {
    if (!hold) return
    const t = setInterval(() => {
      const s = Math.max(0, Math.round((deadline - Date.now()) / 1000))
      setLeft(s)
      if (s === 0) {
        clearInterval(t)
        adopt(null)
        setMsg({ kind: 'err', text: 'Your hold ran out and the seats were released.' })
        loadSeats()
      }
    }, 500)
    return () => clearInterval(t)
  }, [hold, deadline, loadSeats])

  const mine = useMemo(() => new Set(hold?.seats.map(s => s.id) ?? []), [hold])
  const canPick = !!user && !hold && (!event?.waitingRoom || wr?.state === 'ADMITTED')

  const toggle = (s: Seat) => {
    setMsg(null)
    setSelected(prev => {
      const next = new Set(prev)
      if (next.has(s.id)) next.delete(s.id)
      else if (next.size >= 6) setMsg({ kind: 'err', text: 'You can hold at most 6 seats at a time.' })
      else next.add(s.id)
      return next
    })
  }

  const selectedSeats = seats.filter(s => selected.has(s.id))
  const selTotal = selectedSeats.reduce((a, s) => a + s.priceCents, 0)

  const joinQueue = async () => {
    setBusy(true)
    try { setWr(await api<WrStatus>(`/events/${id}/waiting-room/join`, { method: 'POST', body: {} })) }
    catch (e: any) { setMsg({ kind: 'err', text: e.message }) }
    finally { setBusy(false) }
  }

  const placeHold = async () => {
    setBusy(true)
    setMsg(null)
    try {
      const h = await api<Hold>('/holds', { body: { eventId: id, seatIds: [...selected] } })
      adopt(h)
      setSelected(new Set())
    } catch (e: any) {
      if (e instanceof ApiError && e.code === 'SEATS_UNAVAILABLE') {
        const gone = new Set<string>(e.data?.seatIds ?? [])
        setSelected(prev => new Set([...prev].filter(x => !gone.has(x))))
        setMsg({ kind: 'err', text: 'Someone just took some of those seats. Choose others.' })
        loadSeats()
      } else setMsg({ kind: 'err', text: e.message })
    } finally { setBusy(false) }
  }

  const releaseHold = async () => {
    if (!hold) return
    setBusy(true)
    try { await api(`/holds/${hold.id}`, { method: 'DELETE' }); adopt(null); loadSeats() }
    catch (e: any) { setMsg({ kind: 'err', text: e.message }) }
    finally { setBusy(false) }
  }

  const pay = async () => {
    if (!hold) return
    setBusy(true)
    setMsg(null)
    try {
      const r = await api<{ status: string; reason?: string }>('/checkout', {
        body: { holdId: hold.id, paymentToken: declined ? 'tok_fail' : 'tok_visa' },
        headers: { 'Idempotency-Key': idemKey.current },
      })
      if (r.status === 'CONFIRMED') {
        // the stub tears off, then we land on the tickets
        if (reducedMotion()) { nav('/tickets'); return }
        setTorn(true)
        setTimeout(() => nav('/tickets'), 800)
        return
      }
      adopt(null)
      setMsg({ kind: 'err', text: `Payment failed because ${reasonText(r.reason)}. Your seats were released and you were not charged.` })
      loadSeats()
    } catch (e: any) {
      setMsg({ kind: 'err', text: e.message })
      if (e instanceof ApiError && ['HOLD_EXPIRED', 'HOLD_NOT_ACTIVE', 'HOLD_INVALID'].includes(e.code)) { adopt(null); loadSeats() }
    } finally { setBusy(false) }
  }

  if (!event) return <p className="muted">{msg ? msg.text : 'Loading event…'}</p>

  const urgent = left < 60

  return (
    <>
      <Link to="/" className="back">All events</Link>
      <div className="detail-head">
        <div>
          <h1>{event.name}</h1>
          {event.description && <p className="desc">{event.description}</p>}
        </div>
        <dl className="facts">
          <div><dt>Venue</dt><dd>{event.venue}</dd></div>
          <div><dt>When</dt><dd>{whenOf(event.startsAt)}</dd></div>
          <div><dt>Seats left</dt><dd>{event.availableSeats} of {event.totalSeats}</dd></div>
        </dl>
      </div>

      {msg && <div className={`note note-${msg.kind}`} role="status"><p>{msg.text}</p></div>}

      <div className="booking">
        <div className="plan">
          {!user && (
            <div className="gate">
              <h2>Log in to choose seats</h2>
              <p className="muted">You can look at the plan now. You need an account to hold seats.</p>
              <Link className="btn" to="/login">Log in</Link>
            </div>
          )}
          {user && event.waitingRoom && !hold && wr && wr.state !== 'ADMITTED' && (
            <div className="gate">
              {wr.state === 'WAITING' ? (
                <>
                  <h2>You're in the queue</h2>
                  <div className="queue-pos">
                    <b>{wr.position ?? '…'}</b>
                    <span className="muted">{wr.position ? 'in line' : 'finding your place'}</span>
                  </div>
                  <p className="muted">{wr.queueSize} {wr.queueSize === 1 ? 'person is' : 'people are'} waiting. You'll be let in automatically, so keep this tab open.</p>
                  <button className="btn btn-secondary btn-sm" onClick={leaveQueue}>Leave queue</button>
                </>
              ) : (
                <>
                  <h2>This event opens with a waiting room</h2>
                  <p className="muted">Buyers are let in a batch at a time so everyone gets a fair go at the seats. Join the queue to start.</p>
                  <button className="btn" disabled={busy} onClick={joinQueue}>Join the queue</button>
                </>
              )}
            </div>
          )}
          {user && event.waitingRoom && wr?.state === 'ADMITTED' && !hold && (
            <div className="note note-ok">
              <p>You're in. Choose your seats within {fmt(wr.secondsLeft)}.</p>
              <button className="btn btn-quiet btn-sm" onClick={leaveQueue}>Leave queue</button>
            </div>
          )}
          <SeatMap seats={seats} selected={selected} mine={mine} disabled={!canPick} onToggle={toggle} />
        </div>

        <aside className={`stub ${torn ? 'is-torn' : ''}`} aria-label={hold ? 'Checkout' : 'Your seats'}>
          {!hold ? (
            <>
              <div className="stub-top cut-b">
                <h2>Your seats</h2>
                {selectedSeats.length === 0
                  ? <p className="muted">Choose up to 6 seats on the plan.</p>
                  : <Leaders rows={selectedSeats.map(s => ({ id: s.id, label: `${s.rowLabel}${s.seatNumber}`, note: s.section, price: s.priceCents }))} />}
              </div>
              <div className="stub-bottom cut-t">
                <div className="total-line"><span>Total</span><b>{money(selTotal)}</b></div>
                <div className="stack">
                  <button className="btn btn-block" disabled={!canPick || selected.size === 0 || busy} onClick={placeHold}>
                    {busy ? 'Holding…' : 'Hold seats'}
                  </button>
                </div>
                <p className="muted small" style={{ marginTop: 12 }}>Held seats are yours while you pay, then go back on sale if time runs out.</p>
              </div>
            </>
          ) : (
            <>
              <div className="stub-top cut-b">
                <h2>Pay for your seats</h2>
                <div className={`countdown ${urgent ? 'is-urgent' : ''}`} role="timer" aria-label={`${fmt(left)} left to pay`}>{fmt(left)}</div>
                <span className="countdown-cap">left to pay</span>
                <div className={`drain ${urgent ? 'is-urgent' : ''}`} aria-hidden="true"><div style={{ width: `${Math.min(100, (left / holdTotal) * 100)}%` }} /></div>
                <Leaders rows={hold.seats.map(s => ({ id: s.id, label: `${s.rowLabel}${s.seatNumber}`, note: s.section, price: s.priceCents }))} />
              </div>
              <div className="stub-bottom cut-t">
                <div className="total-line"><span>Total</span><b>{money(hold.totalCents)}</b></div>
                <label className="check">
                  <input type="checkbox" checked={declined} onChange={e => setDeclined(e.target.checked)} />
                  Test mode: decline this card
                </label>
                <div className="stack">
                  <button className="btn btn-block" disabled={busy} onClick={pay}>{busy ? 'Paying…' : `Pay ${money(hold.totalCents)}`}</button>
                  <button className="btn btn-secondary btn-block" disabled={busy} onClick={releaseHold}>Release seats</button>
                </div>
                <p className="muted small" style={{ marginTop: 12 }}>Pressing Pay twice won't charge you twice.</p>
              </div>
            </>
          )}
        </aside>
      </div>
    </>
  )
}
