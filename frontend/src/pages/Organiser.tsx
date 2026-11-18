import { FormEvent, useCallback, useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { Bar, BarChart, CartesianGrid, Cell, Pie, PieChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { api, ApiError, EventInfo, getToken, money } from '../api'

type Dash = {
  event: EventInfo
  seats: { total: number; sold: number; held: number; available: number }
  sales: { revenueCents: number; bookings: number; failedBookings: number }
  salesByMinute: { minute: string; tickets: number; revenueCents: number }[]
  recentBookings: { id: string; status: string; totalCents: number; createdAt: string; buyer: string; tickets: number }[]
  live: { holdsCreated: number; holdsExpired: number; failedPayments: number }
  waitingRoom: { queued: number; admitted: number }
  checkIn: { total: number; checkedIn: number }
}

function CheckIn() {
  const [code, setCode] = useState('')
  const [res, setRes] = useState<{ ok: boolean; text: string } | null>(null)
  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!code.trim()) return
    try {
      const r = await api<{ event: string; seat: string; section: string; holder: string }>('/organiser/checkin', { body: { code } })
      setRes({ ok: true, text: `✔ Valid — seat ${r.seat} (${r.section}) · ${r.event} · ${r.holder}` })
    } catch (x: any) {
      const used = x instanceof ApiError && x.code === 'ALREADY_USED'
      setRes({ ok: false, text: used ? `⚠ Already used — checked in at ${new Date(x.data?.usedAt).toLocaleTimeString()}` : `✖ ${x.message}` })
    }
    setCode('')
  }
  return (
    <form className="card form" onSubmit={submit}>
      <h3>Door check-in</h3>
      <p className="muted small">Scan a ticket QR with a USB/phone scanner (or paste the code) and press Enter.</p>
      <input value={code} onChange={e => setCode(e.target.value)} placeholder="TICKET:… or TKT-…" autoComplete="off" />
      {res && <div className={`alert ${res.ok ? 'ok' : 'err'}`}>{res.text}</div>}
      <button className="btn">Check in</button>
    </form>
  )
}

function CreateEvent({ onCreated }: { onCreated: (id: string) => void }) {
  const [f, setF] = useState({
    name: '', venue: '', description: '', startsAt: '', rows: 8, seatsPerRow: 12, price: 50, waitingRoom: false,
  })
  const [err, setErr] = useState('')
  const [busy, setBusy] = useState(false)
  const set = (k: string, v: any) => setF(p => ({ ...p, [k]: v }))

  const submit = async (e: FormEvent) => {
    e.preventDefault()
    setErr('')
    setBusy(true)
    try {
      const ev = await api<EventInfo>('/organiser/events', {
        body: {
          name: f.name, venue: f.venue, description: f.description,
          startsAt: new Date(f.startsAt).toISOString(), rows: +f.rows, seatsPerRow: +f.seatsPerRow,
          priceCents: Math.round(+f.price * 100), waitingRoom: f.waitingRoom,
        },
      })
      onCreated(ev.id)
      setF(p => ({ ...p, name: '', venue: '', description: '' }))
    } catch (x: any) { setErr(x.message) } finally { setBusy(false) }
  }

  return (
    <form className="card form" onSubmit={submit}>
      <h3>Create an event</h3>
      <label>Name<input value={f.name} onChange={e => set('name', e.target.value)} required /></label>
      <label>Venue<input value={f.venue} onChange={e => set('venue', e.target.value)} required /></label>
      <label>Description<input value={f.description} onChange={e => set('description', e.target.value)} /></label>
      <label>Date &amp; time<input type="datetime-local" value={f.startsAt} onChange={e => set('startsAt', e.target.value)} required /></label>
      <div className="three">
        <label>Rows (A…)<input type="number" min={1} max={26} value={f.rows} onChange={e => set('rows', e.target.value)} /></label>
        <label>Seats / row<input type="number" min={1} max={60} value={f.seatsPerRow} onChange={e => set('seatsPerRow', e.target.value)} /></label>
        <label>Base price ($)<input type="number" min={0} step="0.5" value={f.price} onChange={e => set('price', e.target.value)} /></label>
      </div>
      <label className="check"><input type="checkbox" checked={f.waitingRoom} onChange={e => set('waitingRoom', e.target.checked)} /> Use virtual waiting room</label>
      {err && <div className="alert err">{err}</div>}
      <button className="btn" disabled={busy}>{busy ? 'Creating…' : 'Create event'}</button>
    </form>
  )
}

const COLORS = { Sold: '#8b5cf6', Held: '#f59e0b', Available: '#10b981' }

function Dashboard({ id }: { id: string }) {
  const [d, setD] = useState<Dash | null>(null)

  const load = useCallback(() => api<Dash>(`/organiser/events/${id}/dashboard`).then(setD).catch(() => {}), [id])

  useEffect(() => {
    setD(null)
    load()
    let timer: any
    const es = new EventSource(`/api/organiser/events/${id}/stream?access_token=${getToken()}`)
    es.addEventListener('stats', () => { clearTimeout(timer); timer = setTimeout(load, 300) })
    es.onopen = () => { load() }
    const poll = setInterval(load, 10000)
    return () => { es.close(); clearInterval(poll); clearTimeout(timer) }
  }, [id, load])

  if (!d) return <p className="muted">Loading dashboard…</p>
  const pie = [
    { name: 'Sold', value: d.seats.sold },
    { name: 'Held', value: d.seats.held },
    { name: 'Available', value: d.seats.available },
  ]
  const pct = d.seats.total ? Math.round((d.seats.sold / d.seats.total) * 100) : 0

  return (
    <div className="dash">
      <div className="live-dot"><i /> Live</div>
      <div className="stats">
        <div className="stat card"><span>Revenue</span><b>{money(d.sales.revenueCents)}</b></div>
        <div className="stat card"><span>Tickets sold</span><b>{d.seats.sold}<small> / {d.seats.total} ({pct}%)</small></b></div>
        <div className="stat card"><span>Seats on hold</span><b>{d.seats.held}</b></div>
        <div className="stat card"><span>Bookings</span><b>{d.sales.bookings}</b></div>
        <div className="stat card"><span>Failed payments</span><b>{d.sales.failedBookings}</b></div>
        <div className="stat card"><span>Holds expired</span><b>{d.live.holdsExpired}</b></div>
        <div className="stat card"><span>Checked in</span><b>{d.checkIn.checkedIn}<small> / {d.checkIn.total}</small></b></div>
        {d.event.waitingRoom && <div className="stat card"><span>Queue / admitted</span><b>{d.waitingRoom.queued} / {d.waitingRoom.admitted}</b></div>}
      </div>

      <div className="charts">
        <div className="card chart">
          <h4>Tickets sold per minute (last 30 min)</h4>
          <ResponsiveContainer width="100%" height={220}>
            <BarChart data={d.salesByMinute.map(r => ({ ...r, minute: new Date(r.minute).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }) }))}>
              <CartesianGrid strokeDasharray="3 3" stroke="#2a2f45" />
              <XAxis dataKey="minute" stroke="#8b93b3" fontSize={12} />
              <YAxis allowDecimals={false} stroke="#8b93b3" fontSize={12} />
              <Tooltip contentStyle={{ background: '#151a2e', border: '1px solid #2a2f45' }} />
              <Bar dataKey="tickets" fill="#8b5cf6" radius={[4, 4, 0, 0]} />
            </BarChart>
          </ResponsiveContainer>
        </div>
        <div className="card chart">
          <h4>Seat status</h4>
          <ResponsiveContainer width="100%" height={220}>
            <PieChart>
              <Pie data={pie} dataKey="value" nameKey="name" innerRadius={50} outerRadius={80} paddingAngle={2}>
                {pie.map(p => <Cell key={p.name} fill={(COLORS as any)[p.name]} />)}
              </Pie>
              <Tooltip contentStyle={{ background: '#151a2e', border: '1px solid #2a2f45' }} />
            </PieChart>
          </ResponsiveContainer>
          <div className="legend center">
            {pie.map(p => <span key={p.name}><i className="dot" style={{ background: (COLORS as any)[p.name] }} /> {p.name} {p.value}</span>)}
          </div>
        </div>
      </div>

      <div className="card">
        <h4>Recent bookings</h4>
        <table>
          <thead><tr><th>Buyer</th><th>Tickets</th><th>Amount</th><th>Status</th><th>Time</th></tr></thead>
          <tbody>
            {d.recentBookings.map(b => (
              <tr key={b.id}>
                <td>{b.buyer}</td><td>{b.tickets}</td><td>{money(b.totalCents)}</td>
                <td><span className={`badge ${b.status.toLowerCase()}`}>{b.status}</span></td>
                <td>{new Date(b.createdAt).toLocaleTimeString()}</td>
              </tr>
            ))}
            {d.recentBookings.length === 0 && <tr><td colSpan={5} className="muted">No bookings yet.</td></tr>}
          </tbody>
        </table>
      </div>
    </div>
  )
}

export default function Organiser() {
  const [events, setEvents] = useState<EventInfo[]>([])
  const [sel, setSel] = useState<string>('')

  const load = useCallback((pick?: string) =>
    api<EventInfo[]>('/organiser/events').then(list => {
      setEvents(list)
      setSel(cur => pick || cur || list[0]?.id || '')
    }), [])

  useEffect(() => { load() }, [load])

  return (
    <>
      <h1>Organiser dashboard</h1>
      <div className="org-layout">
        <div>
          <CreateEvent onCreated={id => load(id)} />
          <div style={{ height: 14 }} />
          <CheckIn />
          <h3>Your events</h3>
          <div className="event-list">
            {events.map(e => (
              <button key={e.id} className={`card pick ${sel === e.id ? 'active' : ''}`} onClick={() => setSel(e.id)}>
                <b>{e.name}</b>
                <span className="muted small">{e.totalSeats - e.availableSeats}/{e.totalSeats} taken</span>
              </button>
            ))}
            {events.length === 0 && <p className="muted">No events yet — create one above.</p>}
          </div>
          {sel && <Link to={`/events/${sel}`} className="muted small">Open public page →</Link>}
        </div>
        <div>{sel ? <Dashboard id={sel} /> : <div className="card empty">Select or create an event.</div>}</div>
      </div>
    </>
  )
}
