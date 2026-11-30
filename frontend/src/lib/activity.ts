/**
 * Turns audit-trail actions into plain sentences for the notifications centre, and
 * message templates into what the recipient was told. Unknown actions still read sensibly.
 */
export type ActivityEvent = {
  id: string; at: string; action: string; actor: string; entityType: string; entityId: string
  reason: string | null; details: string | null
}

export type Tone = 'teal' | 'amber' | 'red' | 'sky' | 'gray'

const describe: Record<string, [string, Tone]> = {
  'ticket.sold': ['sold ticket', 'teal'],
  'ticket.back-captured': ['entered a manual receipt for', 'amber'],
  'ticket.cancelled': ['cancelled ticket', 'red'],
  'ticket.moved': ['moved a passenger to ticket', 'sky'],
  'ticket.moved-in': ['issued replacement ticket', 'sky'],
  'ticket.boarded': ['boarded a passenger on seat', 'teal'],
  'refund.approved': ['approved a refund of', 'teal'],
  'refund.refused': ['refused a refund of', 'red'],
  'refund.paid': ['paid a refund of', 'amber'],
  'shift.opened': ['opened a shift', 'sky'],
  'shift.closed-by-agent': ['closed a shift, cash counted', 'amber'],
  'shift.confirmed': ['confirmed a cash-up', 'teal'],
  'trip.cancelled': ['cancelled a trip', 'red'],
  'trip.departed': ['marked a bus as departed', 'sky'],
  'trip.extra-added': ['added an extra trip', 'sky'],
  'trip.bus-assigned': ['put bus', 'sky'],
  'trip.timetable-created': ['added to the timetable', 'sky'],
  'trip.timetable-ended': ['ended a timetable', 'amber'],
  'fare.set': ['set new fares', 'amber'],
  'refund-policy.set': ['changed the refund policy', 'amber'],
  'company.staff-added': ['added a staff member', 'teal'],
  'company.staff-removed': ['removed a staff member', 'red'],
  'company.role-granted': ['gave a role', 'teal'],
  'company.role-revoked': ['removed a role', 'red'],
  'network.route-created': ['created a route', 'sky'],
  'network.stop-created': ['added a stop', 'sky'],
  'network.bus-added': ['added bus', 'sky'],
  'network.bus-type-created': ['added a bus type', 'sky'],
  'network.bus-updated': ['updated a bus', 'sky'],
  'network.stop-updated': ['updated a stop', 'sky'],
  'network.office-updated': ['updated a ticket office', 'sky'],
  'network.route-retired': ['retired a route', 'amber'],
  'network.route-passenger-id': ['changed the ID rule on a route', 'amber'],
  'company.activated': ['activated the company on TransitHub', 'teal'],
  'company.setup-email-sent': ['resent a set-up email', 'sky'],
  'network.office-created': ['opened a ticket office', 'sky'],
  'company.established': ['established the company', 'teal'],
  'registration.submitted': ['submitted an application', 'sky'],
  'registration.approved': ['approved an application', 'teal'],
  'registration.rejected': ['declined an application', 'red'],
}

function detail(details: string | null): Record<string, unknown> {
  try { return details ? JSON.parse(details) as Record<string, unknown> : {} } catch { return {} }
}

/** "Joseph Phiri sold ticket TKT-2026-000123 · K250.00" */
export function sentence(e: ActivityEvent): { text: string; tone: Tone } {
  const d = detail(e.details)
  const [verb, tone] = describe[e.action] ?? [e.action.replace(/[.-]/g, ' '), 'gray' as Tone]
  const object = e.action === 'ticket.sold' || e.action === 'ticket.back-captured' ? ` ${d.reference ?? ''}${d.price ? ` · K${d.price}` : ''}`
    : e.action === 'ticket.boarded' ? ` ${d.seat ?? ''}`
    : e.action.startsWith('refund.') && d.amount ? ` K${d.amount}`
    : e.action === 'trip.bus-assigned' ? ` ${d.bus ?? ''} on a trip`
    : e.action === 'network.bus-added' ? ` ${d.registrationNumber ?? ''}`
    : (e.action === 'network.route-created' || e.action === 'network.stop-created' || e.action === 'network.office-created'
       || e.action === 'network.bus-type-created') && d.name ? `: ${d.name}`
    : e.action === 'company.established' && d.companyCode ? ` ${d.companyCode}`
    : ''
  const why = e.reason ? ` (${e.reason})` : ''
  return { text: `${e.actor} ${verb}${object}${why}`.replace(/\s+/g, ' ').trim(), tone }
}

/** What a message told its recipient. */
export const messageLabel: Record<string, string> = {
  'ticket.issued': 'SMS ticket',
  'ticket.trip-cancelled': 'Trip cancelled: move or refund',
  'account.unused-warning': 'Unused account warning',
  'registration.approved': 'Application approved',
  'registration.rejected': 'Application declined',
  'registration.information-requested': 'More information needed',
  'registration.information-provided': 'Information received',
  'registration.verification-assigned': 'Application to check',
  'company.administrator-invitation': 'Administrator invitation',
  'enquiry.received': 'New website enquiry',
}

/** "5 min ago", "3 h ago", "yesterday", "12 Nov" */
export function ago(iso: string, now: Date = new Date()): string {
  const minutes = Math.floor((now.getTime() - new Date(iso).getTime()) / 60000)
  if (minutes < 1) return 'just now'
  if (minutes < 60) return `${minutes} min ago`
  const hours = Math.floor(minutes / 60)
  if (hours < 24) return `${hours} h ago`
  if (hours < 48) return 'yesterday'
  return new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', day: 'numeric', month: 'short' }).format(new Date(iso))
}
