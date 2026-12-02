import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, getToken, money } from '../api'
import { reasonText, whenOf } from '../format'

type Ticket = { id: string; code: string; usedAt?: string | null; rowLabel: string; seatNumber: number; section: string }
type Booking = {
  id: string; status: string; totalCents: number; failureReason?: string; createdAt: string
  eventId: string; eventName: string; venue: string; startsAt: string; tickets: Ticket[]
}
type Notice = { id: string; subject: string; body: string; createdAt: string }

function Qr({ id, label }: { id: string; label: string }) {
  const [src, setSrc] = useState('')
  useEffect(() => {
    let url = ''
    fetch(`/api/tickets/${id}/qr`, { headers: { Authorization: `Bearer ${getToken()}` } })
      .then(r => r.blob())
      .then(b => { url = URL.createObjectURL(b); setSrc(url) })
      .catch(() => {})
    return () => { if (url) URL.revokeObjectURL(url) }
  }, [id])
  return src ? <img className="qr" src={src} alt={label} /> : <div className="qr ph" aria-hidden="true" />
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
    <>
      <div className="page-head"><h1>My tickets</h1></div>
      <div className="tickets-layout">
        <section aria-label="Tickets">
          {!bookings && <p className="muted">Loading your tickets…</p>}
          {bookings && confirmed.length === 0 && (
            <div className="empty">
              <p><b>You don't have any tickets yet.</b></p>
              <p className="muted">Pick an event and hold some seats to get started.</p>
              <Link className="btn btn-sm" to="/">See what's on</Link>
            </div>
          )}

          {confirmed.map(b => (
            <div key={b.id} className="booking-group">
              <h2>{b.eventName}</h2>
              <p>{b.venue}, {whenOf(b.startsAt)}. Paid {money(b.totalCents)}.</p>
              <div className="passes">
                {b.tickets.map(t => (
                  <div className={`pass ${t.usedAt ? 'is-used' : ''}`} key={t.id}>
                    <div className="pass-main cut-r">
                      <p className="pass-event">Admit one</p>
                      <p className="pass-seat">{t.rowLabel}{t.seatNumber}</p>
                      <p className="pass-section">{t.section} seat</p>
                      <p className="pass-code">{t.code}</p>
                    </div>
                    <div className="pass-stub cut-l">
                      <Qr id={t.id} label={`QR code for seat ${t.rowLabel}${t.seatNumber}`} />
                    </div>
                    {t.usedAt && <span className="stamp">Checked in</span>}
                  </div>
                ))}
              </div>
            </div>
          ))}

          {failed.length > 0 && (
            <>
              <h3>Payments that didn't go through</h3>
              <ul className="failed-list">
                {failed.map(b => (
                  <li key={b.id}>
                    {b.eventName}, {money(b.totalCents)}: {reasonText(b.failureReason)}. The seats were released and you were not charged.
                  </li>
                ))}
              </ul>
            </>
          )}
        </section>

        <aside aria-label="Messages">
          <h2>Messages</h2>
          {notices.length === 0 && <p className="muted">Nothing yet. Booking confirmations will show up here.</p>}
          <ul className="notices">
            {notices.map(n => (
              <li key={n.id}>
                <b>{n.subject}</b>
                <p>{n.body}</p>
                <span className="muted small">{new Date(n.createdAt).toLocaleString()}</span>
              </li>
            ))}
          </ul>
        </aside>
      </div>
    </>
  )
}
