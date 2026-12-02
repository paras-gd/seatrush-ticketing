import { FormEvent, useCallback, useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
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
      setRes({ ok: true, text: `Valid ticket: seat ${r.seat} (${r.section}) for ${r.event}, held by ${r.holder}.` })
    } catch (x: any) {
      const used = x instanceof ApiError && x.code === 'ALREADY_USED'
      setRes({ ok: false, text: used ? `Already used. This ticket was checked in at ${new Date(x.data?.usedAt).toLocaleTimeString()}.` : x.message })
    }
    setCode('')
  }
  return (
    <form className="panel form" onSubmit={submit}>
      <h2>Check in at the door</h2>
      <p className="muted small">Scan a ticket's QR code with a scanner, or paste the code, then press Enter.</p>
      <label className="field">Ticket code<input value={code} onChange={e => setCode(e.target.value)} placeholder="TKT-0123456789ABCDEF" autoComplete="off" /></label>
      {res && <div className={`note ${res.ok ? 'note-ok' : 'note-err'}`} role="status"><p>{res.text}</p></div>}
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
    <form className="panel form" onSubmit={submit}>
      <h2>Create an event</h2>
      <label className="field">Name<input value={f.name} onChange={e => set('name', e.target.value)} required /></label>
      <label className="field">Venue<input value={f.venue} onChange={e => set('venue', e.target.value)} required /></label>
      <label className="field">Description<input value={f.description} onChange={e => set('description', e.target.value)} /></label>
      <label className="field">Date and time<input type="datetime-local" value={f.startsAt} onChange={e => set('startsAt', e.target.value)} required /></label>
      <div className="row-3">
        <label className="field">Rows<input type="number" min={1} max={26} value={f.rows} onChange={e => set('rows', e.target.value)} /></label>
        <label className="field">Seats per row<input type="number" min={1} max={60} value={f.seatsPerRow} onChange={e => set('seatsPerRow', e.target.value)} /></label>
        <label className="field">Base price ($)<input type="number" min={0} step="0.5" value={f.price} onChange={e => set('price', e.target.value)} /></label>
      </div>
      <label className="check"><input type="checkbox" checked={f.waitingRoom} onChange={e => set('waitingRoom', e.target.checked)} /> Put buyers in a waiting room first</label>
      {err && <div className="note note-err" role="alert"><p>{err}</p></div>}
      <button className="btn" disabled={busy}>{busy ? 'Creating…' : 'Create event'}</button>
    </form>
  )
}

function Row({ label, value, big }: { label: string; value: React.ReactNode; big?: boolean }) {
  return (
    <li className={big ? 'big' : ''}>
      <span>{label}</span><span className="dots" aria-hidden="true" /><b>{value}</b>
    </li>
  )
}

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

  if (!d) return <p className="muted">Loading the sales report…</p>
  const { seats } = d
  const chart = d.salesByMinute.map(r => ({ ...r, minute: new Date(r.minute).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }) }))

  return (
    <div className="dash">
      <div className="dash-head">
        <h2>{d.event.name}</h2>
        <span className="live"><i /> Updating live</span>
      </div>

      <div className="panel">
        <ul className="ledger">
          <Row big label="Revenue" value={money(d.sales.revenueCents)} />
          <Row label="Tickets sold" value={`${seats.sold} of ${seats.total}`} />
          <Row label="Seats on hold" value={seats.held} />
          <Row label="Paid bookings" value={d.sales.bookings} />
          <Row label="Payments declined" value={d.sales.failedBookings} />
          <Row label="Holds that ran out" value={d.live.holdsExpired} />
          <Row label="Checked in at the door" value={`${d.checkIn.checkedIn} of ${d.checkIn.total}`} />
          {d.event.waitingRoom && <Row label="Waiting room" value={`${d.waitingRoom.queued} in line, ${d.waitingRoom.admitted} inside`} />}
        </ul>
      </div>

      <div className="panel">
        <h3>Seats</h3>
        <div className="seatbar" role="img" aria-label={`${seats.sold} sold, ${seats.held} on hold, ${seats.available} open`}>
          <div className="s-sold" style={{ flexGrow: seats.sold }} />
          <div className="s-held" style={{ flexGrow: seats.held }} />
          <div className="s-open" style={{ flexGrow: seats.available }} />
        </div>
        <p className="seatbar-legend"><span>{seats.sold} sold</span><span>{seats.held} on hold</span><span>{seats.available} open</span></p>
      </div>

      <div className="panel">
        <h3>Tickets sold per minute, last 30 minutes</h3>
        {chart.length === 0 ? <p className="muted">No sales in the last 30 minutes.</p> : (
          <ResponsiveContainer width="100%" height={220}>
            <BarChart data={chart}>
              <CartesianGrid vertical={false} stroke="rgba(14,26,58,0.14)" />
              <XAxis dataKey="minute" stroke="#46526f" fontSize={12} tickLine={false} />
              <YAxis allowDecimals={false} stroke="#46526f" fontSize={12} tickLine={false} axisLine={false} />
              <Tooltip cursor={{ fill: 'rgba(42,63,229,0.08)' }} contentStyle={{ background: '#fff', border: '1px solid rgba(14,26,58,0.3)', borderRadius: 4 }} />
              <Bar dataKey="tickets" name="Tickets" fill="#2a3fe5" radius={[2, 2, 0, 0]} />
            </BarChart>
          </ResponsiveContainer>
        )}
      </div>

      <div className="panel">
        <h3>Recent bookings</h3>
        <div className="scroll">
          <table className="table">
            <thead><tr><th>Buyer</th><th>Tickets</th><th>Amount</th><th>Result</th><th>Time</th></tr></thead>
            <tbody>
              {d.recentBookings.map(b => (
                <tr key={b.id}>
                  <td>{b.buyer}</td><td>{b.tickets}</td><td>{money(b.totalCents)}</td>
                  <td className={b.status === 'CONFIRMED' ? 'is-paid' : 'is-declined'}>{b.status === 'CONFIRMED' ? 'Paid' : 'Declined'}</td>
                  <td>{new Date(b.createdAt).toLocaleTimeString()}</td>
                </tr>
              ))}
              {d.recentBookings.length === 0 && <tr><td colSpan={5} className="muted">No bookings yet.</td></tr>}
            </tbody>
          </table>
        </div>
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
      <div className="page-head"><h1>Organiser</h1></div>
      <div className="org-layout">
        <div className="org-side">
          <div>
            <h2 style={{ marginBottom: 8 }}>Your events</h2>
            <ul className="event-pick">
              {events.map(e => (
                <li key={e.id}>
                  <button className={sel === e.id ? 'active' : ''} onClick={() => setSel(e.id)} aria-pressed={sel === e.id}>
                    <b>{e.name}</b>
                    <span className="muted small">{e.totalSeats - e.availableSeats} of {e.totalSeats} seats taken</span>
                  </button>
                </li>
              ))}
              {events.length === 0 && <li className="muted">You haven't created an event yet.</li>}
            </ul>
            {sel && <p style={{ marginTop: 10 }}><Link to={`/events/${sel}`}>Open the public page</Link></p>}
          </div>
          <CreateEvent onCreated={id => load(id)} />
          <CheckIn />
        </div>
        <div>{sel ? <Dashboard id={sel} /> : <div className="empty"><p><b>Select or create an event</b></p><p className="muted">Its sales report will appear here.</p></div>}</div>
      </div>
    </>
  )
}
