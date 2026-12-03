/**
 * Turns audit-trail actions into plain sentences for the notifications centre, and
 * message templates into what the recipient was told. Unknown actions still read sensibly.
 */
export type ActivityEvent = {
  id: string; at: string; action: string; actor: string; entityType: string; entityId: string
  reason: string | null; details: string | null
  /** WS-1/WS-3: the kind of notification, and whether this person has read it. */
  category?: string; read?: boolean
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
  // Online sales (Release 3)
  'ticket.sold-online': ['sold online: ticket', 'teal'],
  'booking.held': ['held seats online', 'sky'],
  'booking.paid': ['received an online payment for a booking', 'teal'],
  'booking.released': ['released seats held online', 'gray'],
  'booking.refund-due': ['received a late online payment: full refund due', 'red'],
  'payment.requested': ['asked a passenger to approve a payment of', 'sky'],
  'payment.declined': ['saw an online payment declined', 'amber'],
  'payment.timed-out': ['saw an online payment go unanswered', 'amber'],
  'payment.not-sent': ['saw an online payment request fail to reach the mobile-money service', 'gray'],
  'payment.unresolved': ['got no final answer on an online payment in two days: check your statement', 'red'],
  'payment.mismatch':['refused a payment confirmation that did not match', 'red'],
  'refund.requested': ['requested a refund of', 'amber'],
  'ticket.name-changed': ['changed the passenger name on a ticket', 'sky'],
  'online-sales.payout-account-submitted': ['added a payout account', 'amber'],
  'online-sales.payout-account-verified': ['verified the payout account', 'teal'],
  'online-sales.payout-account-rejected': ['rejected the payout account', 'red'],
  'online-sales.switched-on': ['switched online sales on', 'teal'],
  'online-sales.switched-off': ['switched online sales off', 'amber'],
  'online-sales.commission-rate-set': ['set the commission rate', 'amber'],
  // Forgotten departures and shifts (R2-13, R2-14)
  'trip.departed-automatically': ['marked a bus departed: the conductor did not record it', 'amber'],
  'shift.closed-on-behalf': ["closed an absent agent's shift", 'amber'],
}

/**
 * Where a notification leads when clicked (WS-1): the page where the thing it is about can
 * be seen or dealt with. Null when there is nowhere useful to go.
 */
export function linkFor(e: ActivityEvent, platform: boolean): string | null {
  const a = e.action
  if (a.startsWith('ticket.') && e.entityType === 'Ticket') return `/tickets/${e.entityId}`
  if (a.startsWith('refund.') || a.startsWith('shift.') || a === 'booking.refund-due') return '/supervisor'
  if (a.startsWith('booking.') || a.startsWith('payment.')) return '/tickets'
  if (a.startsWith('trip.')) return '/trips'
  if (a === 'fare.set' || a === 'refund-policy.set') return '/fares'
  if (a.startsWith('network.')) return '/network'
  if (a.startsWith('company.staff') || a.startsWith('company.role') || a === 'company.setup-email-sent') return platform ? '/staff' : '/company/staff'
  if (a.startsWith('online-sales.payout-account')) return platform ? '/payout-accounts' : '/online-sales'
  if (a === 'online-sales.commission-rate-set') return platform ? '/commission-rates' : '/online-sales'
  if (a.startsWith('online-sales.')) return '/online-sales'
  if (a.startsWith('registration.') && e.entityType === 'CompanyRegistration') return `/registrations/${e.entityId}`
  if (a.startsWith('enquiry.')) return '/enquiries'
  return null
}

/** The kinds of notification a person can choose to see (Settings, WS-3). */
export const categoryLabel: Record<string, string> = {
  sales: 'Sales and bookings',
  refunds: 'Cancellations and refunds',
  cash: 'Shifts and cash-ups',
  operations: 'Trips, routes, buses and fares',
  staff: 'Staff and roles',
  online: 'Online sales set-up',
  other: 'Everything else',
}

function detail(details: string | null): Record<string, unknown> {
  try { return details ? JSON.parse(details) as Record<string, unknown> : {} } catch { return {} }
}

/** "Joseph Phiri sold ticket TKT-2026-000123 · K250.00" */
export function sentence(e: ActivityEvent): { text: string; tone: Tone } {
  const d = detail(e.details)
  const [verb, tone] = describe[e.action] ?? [e.action.replace(/[.-]/g, ' '), 'gray' as Tone]
  const object = e.action === 'ticket.sold' || e.action === 'ticket.back-captured' || e.action === 'ticket.sold-online'
      ? ` ${d.reference ?? ''}${d.price ? ` · K${d.price}` : ''}`
    : e.action === 'payment.requested' && d.amount ? ` K${d.amount}`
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
  'booking.paid': 'Online booking: ticket link',
  'booking.code': 'Manage-booking code',
  'booking.seats-changed': 'Late payment: seats changed',
  'booking.refund-due': 'Late payment: full refund',
  'payout.submitted': 'Payout account to verify',
  'payout.changed': 'Payout account changed (alert)',
  'payout.verified': 'Payout account verified',
  'payout.rejected': 'Payout account not accepted',
  'alert.refund-to-approve': 'Alert: refund to approve',
  'alert.cashup-to-check': 'Alert: cash-up to check',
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
