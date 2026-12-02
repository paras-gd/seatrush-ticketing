import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, EventInfo, money } from '../api'
import { dayOf, monthOf } from '../format'

const SEGMENTS = 10

/** Ten small seats: filled = taken. A quick read of how full the room is. */
function Meter({ total, available }: { total: number; available: number }) {
  const taken = total ? Math.round(((total - available) / total) * SEGMENTS) : 0
  const filled = available < total ? Math.max(1, taken) : 0
  return (
    <div className="meter" aria-hidden="true">
      {Array.from({ length: SEGMENTS }, (_, i) => <span key={i} className={i < filled ? 'on' : ''} />)}
    </div>
  )
}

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
      <div className="page-head">
        <h1>What's on</h1>
        <p className="lede">Pick an event, choose your seats and hold them while you pay. Seats you hold can't be taken by anyone else.</p>
      </div>

      {err && <div className="note note-err"><p>{err}</p></div>}
      {!events && !err && <p className="muted">Loading events…</p>}
      {events && events.length === 0 && (
        <div className="empty"><p><b>No events yet.</b></p><p className="muted">Organisers can create one from the Organiser page.</p></div>
      )}

      <ul className="tickets">
        {events?.map(e => {
          const soldOut = e.availableSeats === 0
          return (
            <li key={e.id}>
              <Link to={`/events/${e.id}`} className={`ticket ${soldOut ? 'is-sold-out' : ''}`}>
                <div className="ticket-main cut-r">
                  <div className="date" aria-hidden="true">
                    <span className="day">{dayOf(e.startsAt)}</span>
                    <span className="month">{monthOf(e.startsAt)}</span>
                  </div>
                  <div className="ticket-info">
                    <h2 className="ticket-title">{e.name}</h2>
                    <p className="venue">{e.venue}</p>
                    <p>{new Date(e.startsAt).toLocaleDateString(undefined, { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' })}</p>
                    {e.waitingRoom && <p>You'll join a waiting room first.</p>}
                  </div>
                </div>
                <div className="ticket-stub cut-l">
                  {soldOut ? (
                    <span className="stamp">Sold out</span>
                  ) : (
                    <>
                      <div className="price"><span>from</span><b>{money(e.minPriceCents)}</b></div>
                      <Meter total={e.totalSeats} available={e.availableSeats} />
                      <p className="left">{e.availableSeats} of {e.totalSeats} seats left</p>
                    </>
                  )}
                </div>
              </Link>
            </li>
          )
        })}
      </ul>
    </>
  )
}
