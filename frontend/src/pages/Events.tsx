import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, EventInfo, money } from '../api'

export default function Events() {
  const [events, setEvents] = useState<EventInfo[] | null>(null)
  const [err, setErr] = useState('')

  useEffect(() => {
    const load = () => api<EventInfo[]>('/events').then(setEvents).catch(e => setErr(e.message))
    load()
    const t = setInterval(load, 10000)
    return () => clearInterval(t)
  }, [])

  return (
    <>
      <section className="hero">
        <h1>Grab your seat <span className="grad">before it's gone.</span></h1>
        <p>Live seat maps, fair virtual queues, and zero double-bookings — even when thousands click at once.</p>
      </section>
      {err && <div className="alert err">{err}</div>}
      {!events && !err && <p className="muted">Loading events…</p>}
      <div className="grid">
        {events?.map(e => {
          const pct = e.totalSeats ? Math.round(((e.totalSeats - e.availableSeats) / e.totalSeats) * 100) : 0
          return (
            <Link key={e.id} to={`/events/${e.id}`} className="card event-card">
              <div className="event-top">
                <span className="date">{new Date(e.startsAt).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' })}</span>
                {e.waitingRoom && <span className="tag">Virtual queue</span>}
              </div>
              <h3>{e.name}</h3>
              <p className="muted">{e.venue}</p>
              <div className="bar"><div style={{ width: `${pct}%` }} /></div>
              <div className="event-foot">
                <span>{e.availableSeats === 0 ? 'Sold out' : `${e.availableSeats} of ${e.totalSeats} left`}</span>
                <strong>from {money(e.minPriceCents)}</strong>
              </div>
            </Link>
          )
        })}
      </div>
    </>
  )
}
