import { describe, expect, it } from 'vitest'
import { freeSeats, kwacha, kwachaShort, seatRows, stopPairs, timeOf, zambiaToday, formatPhone } from './ticketing'

describe('seatRows', () => {
  it('numbers a 2+2 coach row by row with the aisle in the middle', () => {
    const rows = seatRows(15, 'AB-CD')
    expect(rows).toHaveLength(15)
    expect(rows[0]).toEqual([1, 2, null, 3, 4])
    expect(rows[1]).toEqual([5, 6, null, 7, 8])
    expect(rows[14]).toEqual([57, 58, null, 59, 60])
  })

  it('handles 1+2 and 2+3 layouts', () => {
    expect(seatRows(2, 'A-BC')).toEqual([[1, null, 2, 3], [4, null, 5, 6]])
    expect(seatRows(1, 'AB-CDE')).toEqual([[1, 2, null, 3, 4, 5]])
  })

  it('gives every seat exactly once', () => {
    const seats = seatRows(12, 'AB-CDE').flat().filter((n): n is number => n !== null)
    expect(seats).toEqual(Array.from({ length: 60 }, (_, i) => i + 1))
  })
})

describe('money and time', () => {
  it('shows kwacha with two decimals', () => {
    expect(kwacha(250)).toBe('K250.00')
    expect(kwacha(12.5)).toBe('K12.50')
    expect(kwacha(212030)).toBe('K212,030.00')
    expect(kwacha(-30)).toBe('-K30.00')
    expect(kwachaShort(544442.5)).toBe('K544,443')
    expect(kwachaShort(9999.5)).toBe('K9,999.50')
  })

  it('shows times in Zambia time (UTC+2), whatever the device is set to', () => {
    expect(timeOf('2026-12-01T04:00:00Z')).toBe('06:00')
    expect(timeOf('2026-12-01T22:30:00Z')).toBe('00:30')
  })

  it("knows Zambia's date late at night UTC", () => {
    expect(zambiaToday(new Date('2026-11-28T23:30:00Z'))).toBe('2026-11-29')
  })
})

describe('stopPairs', () => {
  it('lists every journey from a stop to a later one', () => {
    const pairs = stopPairs(['Lusaka', 'Mazabuka', 'Choma', 'Livingstone'])
    expect(pairs).toHaveLength(6)
    expect(pairs[0].label).toBe('Lusaka → Mazabuka')
    expect(pairs.at(-1)).toEqual({ from: 2, to: 3, label: 'Choma → Livingstone' })
    expect(pairs.every((p) => p.to > p.from)).toBe(true)
  })
})

describe('freeSeats', () => {
  it('counts a seat taken on two overlapping stretches once', () => {
    expect(freeSeats(60, [3, 7, 7])).toBe(58)
  })
})

describe('formatPhone', () => {
  it('groups a Zambian number for reading and leaves anything else alone', () => {
    expect(formatPhone('+260966555102')).toBe('+260 966 555 102')
    expect(formatPhone('0977 123 456')).toBe('0977 123 456')
  })
})
