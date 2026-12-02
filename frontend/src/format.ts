// Small display helpers shared by the pages.

export const dayOf = (iso: string) => new Date(iso).getDate()

export const monthOf = (iso: string) => new Date(iso).toLocaleDateString(undefined, { month: 'short' })

/** "Saturday 14 December, 7:30 pm" */
export const whenOf = (iso: string) =>
  new Date(iso).toLocaleString(undefined, { weekday: 'long', day: 'numeric', month: 'long', hour: 'numeric', minute: '2-digit' })

/** Turns API failure codes into something a person can read. */
export const reasonText = (code?: string) => {
  if (!code) return 'unknown reason'
  if (code.startsWith('CARD_DECLINED')) return 'the card was declined'
  if (code === 'PAYMENT_ERROR') return 'the payment service did not respond'
  if (code === 'TICKET_ISSUE_FAILED_REFUNDED') return 'the tickets could not be issued, so the payment was refunded'
  return code.toLowerCase().replace(/_/g, ' ')
}
