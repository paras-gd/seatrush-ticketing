import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { api, ApiError, EventInfo, Hold, Seat, WrStatus, getToken, money, uuid } from '../api'
import { useAuth } from '../auth'
import SeatMap from '../components/SeatMap'

const fmt = (s: number) => `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`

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
  const [wr, setWr] = useState<WrStatus | null>(null)
  const [msg, setMsg] = useState<{ kind: 'err' | 'ok'; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const [declined, setDeclined] = useState(false)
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
        setMsg({ kind: 'err', text: 'Your hold expired and the seats were released.' })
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
        setMsg({ kind: 'err', text: 'Someone just grabbed some of those seats. Pick again!' })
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
      if (r.status === 'CONFIRMED') { nav('/tickets') }
      else {
        adopt(null)
        setMsg({ kind: 'err', text: `Payment failed (${r.reason}). Your seats were released — nothing was charged.` })
        loadSeats()
      }
    } catch (e: any) {
      setMsg({ kind: 'err', text: e.message })
      if (e instanceof ApiError && ['HOLD_EXPIRED', 'HOLD_NOT_ACTIVE', 'HOLD_INVALID'].includes(e.code)) { adopt(null); loadSeats() }
    } finally { setBusy(false) }
  }

  if (!event) return <p className="muted">{msg ? msg.text : 'Loading…'}</p>

  return (
    <>
      <Link to="/" className="back">← All events</Link>
      <div className="detail-head">
        <div>
          <h1>{event.name}</h1>
          <p className="muted">{event.venue} · {new Date(event.startsAt).toLocaleString()}</p>
          {event.description && <p>{event.description}</p>}
        </div>
        <div className="pill-row">
          {event.waitingRoom && <span className="tag">Virtual queue</span>}
          <span className="tag alt">{event.availableSeats} seats left</span>
        </div>
      </div>

      {msg && <div className={`alert ${msg.kind}`}>{msg.text}</div>}

      <div className="booking">
        <div className="card map-card">
          {!user && (
            <div className="gate">
              <p>Log in to pick your seats.</p>
              <Link className="btn" to="/login">Log in</Link>
            </div>
          )}
          {user && event.waitingRoom && !hold && wr && wr.state !== 'ADMITTED' && (
            <div className="gate">
              {wr.state === 'WAITING' ? (
                <>
                  <h3>You're in the queue</h3>
                  <div className="big">{wr.position ? `#${wr.position}` : '…'}</div>
                  <p className="muted">{wr.queueSize} waiting · you'll be let in automatically. Keep this tab open.</p>
                  <button className="btn ghost sm" onClick={leaveQueue}>Leave queue</button>
                </>
              ) : (
                <>
                  <h3>High demand — virtual waiting room</h3>
                  <p className="muted">To keep things fair, buyers are admitted in small batches.</p>
                  <button className="btn" disabled={busy} onClick={joinQueue}>Join the queue</button>
                </>
              )}
            </div>
          )}
          {user && event.waitingRoom && wr?.state === 'ADMITTED' && !hold && (
            <div className="alert ok row-between">
              <span>You're in! Pick your seats — admission lasts {fmt(wr.secondsLeft)}.</span>
              <button className="btn ghost sm" onClick={leaveQueue}>Leave</button>
            </div>
          )}
          <SeatMap seats={seats} selected={selected} mine={mine} disabled={!canPick} onToggle={toggle} />
        </div>

        <aside className="card side">
          {!hold ? (
            <>
              <h3>Your selection</h3>
              {selectedSeats.length === 0 && <p className="muted">Click seats on the map. Up to 6 per order.</p>}
              <ul className="lines">
                {selectedSeats.map(s => (
                  <li key={s.id}><span>{s.rowLabel}{s.seatNumber} <em>{s.section}</em></span><b>{money(s.priceCents)}</b></li>
                ))}
              </ul>
              <div className="total"><span>Total</span><b>{money(selTotal)}</b></div>
              <button className="btn block" disabled={!canPick || selected.size === 0 || busy} onClick={placeHold}>
                {busy ? 'Holding…' : 'Hold these seats'}
              </button>
              <p className="muted small">Seats are held for a few minutes while you check out.</p>
            </>
          ) : (
            <>
              <h3>Checkout</h3>
              <div className={`timer ${left < 60 ? 'urgent' : ''}`}>⏱ {fmt(left)} left</div>
              <ul className="lines">
                {hold.seats.map(s => (
                  <li key={s.id}><span>{s.rowLabel}{s.seatNumber} <em>{s.section}</em></span><b>{money(s.priceCents)}</b></li>
                ))}
              </ul>
              <div className="total"><span>Total</span><b>{money(hold.totalCents)}</b></div>
              <label className="check">
                <input type="checkbox" checked={declined} onChange={e => setDeclined(e.target.checked)} />
                Simulate a declined card (tests the rollback)
              </label>
              <button className="btn block" disabled={busy} onClick={pay}>{busy ? 'Processing…' : `Pay ${money(hold.totalCents)}`}</button>
              <button className="btn ghost block" disabled={busy} onClick={releaseHold}>Release seats</button>
              <p className="muted small">Double-clicking is safe — payments use an idempotency key.</p>
            </>
          )}
        </aside>
      </div>
    </>
  )
}
