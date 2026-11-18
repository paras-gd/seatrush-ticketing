import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, getToken, money } from '../api'

type Ticket = { id: string; code: string; usedAt?: string | null; rowLabel: string; seatNumber: number; section: string }
type Booking = {
  id: string; status: string; totalCents: number; failureReason?: string; createdAt: string
  eventId: string; eventName: string; venue: string; startsAt: string; tickets: Ticket[]
}
type Notice = { id: string; subject: string; body: string; createdAt: string }

function Qr({ id }: { id: string }) {
  const [src, setSrc] = useState('')
  useEffect(() => {
    let url = ''
    fetch(`/api/tickets/${id}/qr`, { headers: { Authorization: `Bearer ${getToken()}` } })
      .then(r => r.blob())
      .then(b => { url = URL.createObjectURL(b); setSrc(url) })
      .catch(() => {})
    return () => { if (url) URL.revokeObjectURL(url) }
  }, [id])
  return src ? <img className="qr" src={src} alt="Ticket QR code" /> : <div className="qr ph" />
}

export default function Tickets() {
  const [bookings, setBookings] = useState<Booking[] | null>(null)
  const [notices, setNotices] = useState<Notice[]>([])

  useEffect(() => {
    const load = () => {
      api<Booking[]>('/bookings').then(setBookings)
      api<Notice[]>('/notifications').then(setNotices)
    }
    load()
    const t = setInterval(load, 5000)
    return () => clearInterval(t)
  }, [])

  const confirmed = bookings?.filter(b => b.status === 'CONFIRMED') ?? []
  const failed = bookings?.filter(b => b.status === 'FAILED') ?? []

  return (
    <div className="tickets-layout">
      <section>
        <h1>My tickets</h1>
        {!bookings && <p className="muted">Loading…</p>}
        {bookings && confirmed.length === 0 && (
          <div className="card empty">No tickets yet. <Link to="/">Find an event →</Link></div>
        )}
        {confirmed.map(b => (
          <div key={b.id} className="card booking-card">
            <div className="bk-head">
              <div>
                <h3>{b.eventName}</h3>
                <p className="muted">{b.venue} · {new Date(b.startsAt).toLocaleString()}</p>
              </div>
              <b>{money(b.totalCents)}</b>
            </div>
            <div className="ticket-list">
              {b.tickets.map(t => (
                <div className="ticket" key={t.id}>
                  <Qr id={t.id} />
                  <div>
                    <div className="seat-big">{t.rowLabel}{t.seatNumber}</div>
                    <div className="muted small">{t.section} {t.usedAt && <span className="badge used">Checked in</span>}</div>
                    <code>{t.code}</code>
                  </div>
                </div>
              ))}
            </div>
          </div>
        ))}
        {failed.length > 0 && (
          <>
            <h3 className="muted">Failed attempts</h3>
            {failed.map(b => (
              <div key={b.id} className="card failed">
                {b.eventName} · {money(b.totalCents)} · {b.failureReason} — seats were released, nothing charged.
              </div>
            ))}
          </>
        )}
      </section>

      <aside>
        <h2>Notifications</h2>
        {notices.length === 0 && <p className="muted">Nothing yet.</p>}
        {notices.map(n => (
          <div key={n.id} className="card notice">
            <b>{n.subject}</b>
            <p>{n.body}</p>
            <span className="muted small">{new Date(n.createdAt).toLocaleString()}</span>
          </div>
        ))}
      </aside>
    </div>
  )
}
