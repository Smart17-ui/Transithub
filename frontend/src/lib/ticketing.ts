/**
 * Pure helpers for the ticket office screens, kept free of React so they can be unit-tested.
 */

/**
 * The seat map of a bus: one array per row, front first. Numbers are seats (1..n, row by
 * row, left to right), null is the aisle. `seatColumns` describes one row, e.g. "AB-CD" (2+2).
 */
export function seatRows(seatRows: number, seatColumns: string): (number | null)[][] {
  const layout = seatColumns.split('')
  const perRow = layout.filter((c) => c !== '-').length
  return Array.from({ length: seatRows }, (_, r) => {
    let n = r * perRow
    return layout.map((c) => (c === '-' ? null : ++n))
  })
}

/** "K250.00", "K12,450.50" */
export const kwacha = (amount: number) =>
  `${amount < 0 ? '-' : ''}K${Math.abs(amount).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`

/** For headline figures: "K544,443" (whole kwacha from K10,000), otherwise like kwacha(). */
export const kwachaShort = (amount: number) =>
  Math.abs(amount) >= 10_000 ? `K${Math.round(amount).toLocaleString('en-US')}` : kwacha(amount)

/** "06:00", in Zambia time whatever the device's own time zone. */
export const timeOf = (iso: string) =>
  new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', hour: '2-digit', minute: '2-digit' }).format(new Date(iso))

/** Today's date in Zambia as YYYY-MM-DD (for date pickers and trip lists). */
export const zambiaToday = (now: Date = new Date()) =>
  new Intl.DateTimeFormat('en-CA', { timeZone: 'Africa/Lusaka' }).format(now)

/** Every journey a passenger can buy on a route: each stop to each later stop. */
export function stopPairs(stopNames: string[]): { from: number; to: number; label: string }[] {
  const pairs: { from: number; to: number; label: string }[] = []
  for (let i = 0; i < stopNames.length; i++)
    for (let j = i + 1; j < stopNames.length; j++)
      pairs.push({ from: i, to: j, label: `${stopNames[i]} → ${stopNames[j]}` })
  return pairs
}

/** Seats still free for a stretch, given those taken for any overlapping part of it. */
export const freeSeats = (seatCount: number, taken: number[]) => seatCount - new Set(taken).size

/** "+260966555102" → "+260 966 555 102" (easier to read and check). */
export const formatPhone = (phone: string) => {
  const m = /^\+260(\d{3})(\d{3})(\d{3})$/.exec(phone.replace(/\s/g, ''))
  return m ? `+260 ${m[1]} ${m[2]} ${m[3]}` : phone
}
