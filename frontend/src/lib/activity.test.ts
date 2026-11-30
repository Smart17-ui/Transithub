import { describe, expect, it } from 'vitest'
import { ago, sentence, type ActivityEvent } from './activity'

const event = (action: string, details: object | null = null, reason: string | null = null): ActivityEvent => ({
  id: '1', at: '2026-11-29T08:00:00Z', action, actor: 'Joseph Phiri', entityType: 'Ticket', entityId: 'x',
  reason, details: details ? JSON.stringify(details) : null,
})

describe('sentence', () => {
  it('describes a sale with its ticket and price', () => {
    expect(sentence(event('ticket.sold', { reference: 'TKT-2026-000123', price: '250.00' })))
      .toEqual({ text: 'Joseph Phiri sold ticket TKT-2026-000123 · K250.00', tone: 'teal' })
  })

  it('adds the reason when there is one', () => {
    expect(sentence(event('trip.cancelled', null, 'Bus broke down')).text).toBe('Joseph Phiri cancelled a trip (Bus broke down)')
  })

  it('describes refunds with the amount', () => {
    expect(sentence(event('refund.approved', { amount: '120.00' })).text).toBe('Joseph Phiri approved a refund of K120.00')
  })

  it('still reads sensibly for an action it does not know', () => {
    expect(sentence(event('something.new-happened'))).toEqual({ text: 'Joseph Phiri something new happened', tone: 'gray' })
  })

  it('survives broken details', () => {
    expect(sentence({ ...event('ticket.sold'), details: '{not json' }).text).toBe('Joseph Phiri sold ticket')
  })
})

describe('ago', () => {
  const now = new Date('2026-11-29T10:00:00Z')
  it('speaks in minutes, hours, yesterday, then a date', () => {
    expect(ago('2026-11-29T09:59:40Z', now)).toBe('just now')
    expect(ago('2026-11-29T09:55:00Z', now)).toBe('5 min ago')
    expect(ago('2026-11-29T07:00:00Z', now)).toBe('3 h ago')
    expect(ago('2026-11-28T08:00:00Z', now)).toBe('yesterday')
    expect(ago('2026-11-12T08:00:00Z', now)).toBe('12 Nov')
  })
})
