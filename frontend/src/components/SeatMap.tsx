import { Seat, money } from '../api'

type Props = {
  seats: Seat[]
  selected: Set<string>
  mine: Set<string>
  disabled?: boolean
  onToggle: (s: Seat) => void
}

export default function SeatMap({ seats, selected, mine, disabled, onToggle }: Props) {
  const rows = new Map<string, Seat[]>()
  for (const s of seats) {
    if (!rows.has(s.rowLabel)) rows.set(s.rowLabel, [])
    rows.get(s.rowLabel)!.push(s)
  }
  return (
    <div className="seatmap">
      <div className="stage">STAGE</div>
      <div className="rows">
        {[...rows.entries()].map(([label, list]) => (
          <div className="row" key={label}>
            <span className="row-label">{label}</span>
            <div className="row-seats">
              {list.map(s => {
                const isMine = mine.has(s.id)
                const isSel = selected.has(s.id)
                const cls = isMine ? 'mine' : isSel ? 'selected' : s.status.toLowerCase()
                const clickable = !disabled && !isMine && s.status === 'AVAILABLE'
                return (
                  <button
                    key={s.id}
                    className={`seat ${cls} ${s.section === 'Premium' ? 'premium' : ''}`}
                    disabled={!clickable && !isSel}
                    title={`${label}${s.seatNumber} · ${s.section} · ${money(s.priceCents)} · ${isMine ? 'held by you' : s.status.toLowerCase()}`}
                    onClick={() => onToggle(s)}
                  >
                    {s.seatNumber}
                  </button>
                )
              })}
            </div>
            <span className="row-label">{label}</span>
          </div>
        ))}
      </div>
      <div className="legend">
        <span><i className="seat available" /> Available</span>
        <span><i className="seat selected" /> Selected</span>
        <span><i className="seat mine" /> Held by you</span>
        <span><i className="seat held" /> Held by others</span>
        <span><i className="seat sold" /> Sold</span>
        <span><i className="seat available premium" /> Premium</span>
      </div>
    </div>
  )
}
