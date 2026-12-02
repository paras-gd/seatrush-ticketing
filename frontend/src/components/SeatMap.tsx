import { Seat, money } from '../api'

type Props = {
  seats: Seat[]
  selected: Set<string>
  mine: Set<string>
  disabled?: boolean
  onToggle: (s: Seat) => void
}

const STATUS_TEXT: Record<Seat['status'], string> = { AVAILABLE: 'available', HELD: 'held by someone else', SOLD: 'sold' }

export default function SeatMap({ seats, selected, mine, disabled, onToggle }: Props) {
  const rows = new Map<string, Seat[]>()
  for (const s of seats) {
    if (!rows.has(s.rowLabel)) rows.set(s.rowLabel, [])
    rows.get(s.rowLabel)!.push(s)
  }

  let lastSection = ''
  const body: JSX.Element[] = []
  rows.forEach((list, label) => {
    const section = list[0].section
    if (section !== lastSection) {
      lastSection = section
      body.push(
        <div className="plan-section" key={`s-${label}`}>
          <span>{section}</span>
          <span>{money(list[0].priceCents)} each</span>
        </div>,
      )
    }
    body.push(
      <div className="plan-row" key={label} role="group" aria-label={`Row ${label}`}>
        <span className="plan-label" aria-hidden="true">{label}</span>
        <div className="plan-seats">
          {list.map(s => {
            const isMine = mine.has(s.id)
            const isSel = selected.has(s.id)
            const state = isMine ? 'mine' : isSel ? 'selected' : s.status.toLowerCase()
            const clickable = !disabled && !isMine && s.status === 'AVAILABLE'
            const status = isMine ? 'held for you' : isSel ? 'selected' : STATUS_TEXT[s.status]
            return (
              <button
                key={s.id}
                className={`seat ${state} ${s.section === 'Premium' ? 'premium' : ''}`}
                disabled={!clickable && !isSel}
                aria-pressed={isSel}
                aria-label={`Row ${label}, seat ${s.seatNumber}, ${s.section}, ${money(s.priceCents)}, ${status}`}
                onClick={() => onToggle(s)}
              >
                {s.seatNumber}
              </button>
            )
          })}
        </div>
        <span className="plan-label" aria-hidden="true">{label}</span>
      </div>,
    )
  })

  return (
    <div>
      <div className="plan-scroll">
        <div className="plan-stage">Stage</div>
        <div className="plan-rows" style={{ ['--cols' as any]: Math.max(...[...rows.values()].map(r => r.length), 1) }}>{body}</div>
      </div>
      <ul className="legend" aria-label="Seat key">
        <li><i className="seat" aria-hidden="true" /> Open</li>
        <li><i className="seat premium" aria-hidden="true" /> Premium</li>
        <li><i className="seat selected" aria-hidden="true" /> Selected</li>
        <li><i className="seat mine" aria-hidden="true" /> Held for you</li>
        <li><i className="seat held" aria-hidden="true" /> Held by someone else</li>
        <li><i className="seat sold" aria-hidden="true" /> Sold</li>
      </ul>
    </div>
  )
}
