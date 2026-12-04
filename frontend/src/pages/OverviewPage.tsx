import { Anchor, Button, Group, Stack, Text } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { IconBus, IconChartBar, IconChevronRight, IconLayoutDashboard } from '@tabler/icons-react'
import { LIVE } from '../lib/live'
import { api } from '../api/client'
import type { Overview } from '../api/types'
import { ApiError, useMe } from '../components/common'
import { PageHeader } from '../components/PageHeader'
import { Kpi, KpiStrip, Meter, Panel, Pill, change, type Tone } from '../components/Panels'
import { kwacha, kwachaShort, timeOf } from '../lib/ticketing'

/**
 * A bus company's day at a glance (workspace look v2): key figures, tickets over the last
 * seven days by channel, today's trips, the next departures with bus and driver, what needs
 * attention, seats sold by route and today's takings. Money only for those who see sales.
 */
const dayLabel = (iso: string) => new Intl.DateTimeFormat('en-GB', { weekday: 'short' }).format(new Date(iso + 'T12:00:00Z'))
const dayOfDeparture = (iso: string) => new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', weekday: 'short', day: 'numeric', month: 'short' }).format(new Date(iso))
const plural = (n: number, one: string, many = one + 's') => `${n} ${n === 1 ? one : many}`

type Task = { show: boolean; to: string; tone: 'bad' | 'warn' | 'info'; title: string; detail: string }

export function OverviewPage({ token, name }: { token: string; name: string | null }) {
  const { can } = useMe(token)
  const overview = useQuery({ queryKey: ['overview'], queryFn: () => api.overview(token), ...LIVE })
  const o = overview.data
  const firstName = name?.split(' ')[0]
  const hour = Number(new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', hour: 'numeric', hour12: false }).format(new Date()))
  const greeting = hour < 12 ? 'Good morning' : hour < 17 ? 'Good afternoon' : 'Good evening'
  const money = o?.cashToday != null

  const tasks: Task[] = o ? ([
    { show: can('trip.manage') && o.tripsWithoutDriver > 0, to: '/trips', tone: 'bad', title: `${plural(o.tripsWithoutDriver, 'trip')} without a driver`, detail: 'In the next 7 days. A trip can only leave with a driver.' },
    { show: can('trip.manage') && o.tripsWithoutBus > 0, to: '/trips', tone: 'bad', title: `${plural(o.tripsWithoutBus, 'trip')} without a bus`, detail: 'In the next 7 days. A trip can only leave with a bus.' },
    { show: can('refund.approve') && o.paymentsUnresolved > 0, to: '/supervisor', tone: 'bad', title: `${plural(o.paymentsUnresolved, 'online payment')} to check`, detail: 'No final answer from the mobile-money provider. Check your statement.' },
    { show: can('refund.approve') && o.refundsToApprove > 0, to: '/supervisor', tone: 'warn', title: `${plural(o.refundsToApprove, 'refund')} to approve`, detail: 'Waiting for a supervisor' },
    { show: can('shift.confirm') && o.cashUpsToCheck > 0, to: '/supervisor', tone: 'warn', title: `${plural(o.cashUpsToCheck, 'cash-up')} to check`, detail: 'Counter shifts closed and waiting for a count' },
    { show: can('ticket.sell') && o.refundsToPay > 0, to: '/counter', tone: 'warn', title: `${plural(o.refundsToPay, 'approved refund')} to pay`, detail: 'Pay at the counter' },
    { show: can('ticket.cancel') && o.passengersToResolve > 0, to: '/counter', tone: 'warn', title: `${plural(o.passengersToResolve, 'passenger')} of cancelled trips`, detail: 'Move them to another trip or refund them' },
    { show: can('shift.confirm') && o.shiftsOverdue > 0, to: '/supervisor', tone: 'warn', title: `${plural(o.shiftsOverdue, 'shift')} open over 12 hours`, detail: 'A counter may have been left open' },
    { show: can('trip.manage') && o.driversPapersExpiring > 0, to: '/drivers', tone: 'info', title: `${plural(o.driversPapersExpiring, "driver's papers", "drivers' papers")} running out`, detail: 'Licence or PSV permit expires within 30 days' },
    { show: can('trip.manage') && o.departuresNotRecorded > 0, to: '/trips', tone: 'info', title: `${plural(o.departuresNotRecorded, 'departure')} not recorded by the conductor`, detail: 'In the last 24 hours, marked departed by TransitHub' },
  ] satisfies Task[]).filter((t) => t.show) : []

  return (
    <Stack gap={20}>
      <PageHeader icon={IconLayoutDashboard} section={o ? `${o.companyName} · ${o.companyCode}` : 'Overview'}
        title={`${greeting}${firstName ? `, ${firstName}` : ''}`}
        description="Today across your routes, counters and buses. Updates every 15 seconds; changes compare with this time yesterday."
        actions={can('sales.view') && (
          <Button component={Link} to="/reports" color="navy" leftSection={<IconChartBar size={16} />}>Reports</Button>
        )} />
      {overview.error && <ApiError error={overview.error} />}

      <KeyFigures o={o} money={money} attention={tasks.length} />

      <div className="ws-row">
        <TicketsChart o={o} className="wide" />
        <TripsToday o={o} className="narrow" />
      </div>

      <div className="ws-row">
        <Departures o={o} className="wide" />
        <Panel className="narrow" id="attention" title="Needs attention" bodyless
          action={tasks.length > 0 && <Pill tone="warn">{tasks.length}</Pill>}>
          {tasks.length === 0
            ? <div className="ws-panel-body"><Text size="sm" c="dimmed">Nothing waiting. All clear.</Text></div>
            : (
              <ul className="attention">
                {tasks.map((t) => (
                  <li key={t.title}>
                    <Link to={t.to}>
                      <span className={`dot dot-${t.tone}`} aria-hidden="true" />
                      <span style={{ flex: 1, minWidth: 0 }}>
                        <Text component="span" display="block" size="sm" fw={600}>{t.title}</Text>
                        <Text component="span" display="block" size="xs" c="dimmed">{t.detail}</Text>
                      </span>
                      <IconChevronRight size={16} color="var(--muted)" aria-hidden="true" />
                    </Link>
                  </li>
                ))}
              </ul>
            )}
        </Panel>
      </div>

      <div className="ws-row">
        <RouteLoads o={o} className="half" />
        {money && o?.channelsToday && <Takings c={o.channelsToday} className="half" />}
      </div>
    </Stack>
  )
}

function KeyFigures({ o, money, attention }: { o: Overview | undefined; money: boolean; attention: number }) {
  const today = o?.lastSevenDays[6]
  const yesterday = o?.yesterdaySoFar   // up to this time yesterday: like with like
  const load = o && o.seatsToday ? Math.round((o.seatsSoldToday / o.seatsToday) * 100) : 0
  const taken = o ? (o.cashToday ?? 0) + (o.mobileMoneyToday ?? 0) : 0
  return (
    <KpiStrip>
      <Kpi label="Trips today" value={o?.tripsToday ?? '–'}
        hint={o ? `${o.tripsDeparted} departed · ${o.tripsCancelled} cancelled` : ' '} />
      <Kpi label="Seats sold" value={o ? `${load}%` : '–'}
        hint={o ? `${o.seatsSoldToday.toLocaleString('en-US')} of ${o.seatsToday.toLocaleString('en-US')} seats` : ' '} />
      <Kpi label="Tickets sold" value={o?.ticketsSoldToday ?? '–'}
        delta={o && yesterday ? change(o.ticketsSoldToday, yesterday.tickets) : null}
        hint={today ? `Counter ${today.counterTickets} · Online ${today.onlineTickets}` : ' '} />
      {money ? (
        <Kpi label="Taken today" value={kwachaShort(taken)}
          delta={yesterday?.takings != null ? change(taken, yesterday.takings) : null}
          hint={o ? `Cash ${kwacha(o.cashToday ?? 0)} · Mobile ${kwacha(o.mobileMoneyToday ?? 0)}` : ' '} />
      ) : (
        <Kpi label="Counters open" value={o?.shiftsOpen ?? '–'} hint="Ticket office shifts open now" />
      )}
      <Kpi label="Needs attention" value={o ? attention : '–'} warn={attention > 0}
        hint={attention > 0 ? 'See the list below' : 'All clear'} />
    </KpiStrip>
  )
}

function TicketsChart({ o, className }: { o: Overview | undefined; className: string }) {
  const days = o?.lastSevenDays ?? []
  const max = Math.max(1, ...days.map((d) => d.tickets))
  return (
    <Panel className={className} id="week" title="Tickets sold, last 7 days" sub="Counter and online, by day of sale"
      action={<Group gap="md"><span className="legend"><i className="c-counter" />Counter</span><span className="legend"><i className="c-online" />Online</span></Group>}>
      <div className="bars" role="img" aria-label={days.map((d) => `${dayLabel(d.date)}: ${d.counterTickets} counter, ${d.onlineTickets} online`).join('; ')}>
        {days.map((d) => (
          <div key={d.date} className="bars-col" title={`${d.tickets} tickets${d.takings != null ? ` · ${kwacha(d.takings)}` : ''}`}>
            <Text size="xs" fw={700} className="num">{d.tickets}</Text>
            <div className="bars-stack">
              <div className="c-online" style={{ height: `${(d.onlineTickets / max) * 170}px`, borderRadius: '3px 3px 0 0' }} />
              <div className="c-counter" style={{ height: `${Math.max(d.tickets ? 0 : 2, (d.counterTickets / max) * 170)}px` }} />
            </div>
          </div>
        ))}
      </div>
      <div className="bars-labels" aria-hidden="true">{days.map((d) => <span key={d.date}>{dayLabel(d.date)}</span>)}</div>
    </Panel>
  )
}

function TripsToday({ o, className }: { o: Overview | undefined; className: string }) {
  const total = o?.tripsToday ?? 0
  const departed = o?.tripsDeparted ?? 0
  const cancelled = o?.tripsCancelled ?? 0
  const toLeave = Math.max(0, total - departed - cancelled)
  const parts = [
    { label: 'Departed', n: departed, color: 'var(--ok)' },
    { label: 'Still to leave', n: toLeave, color: 'var(--sky)' },
    { label: 'Cancelled', n: cancelled, color: '#D9480F' },
  ]
  const C = 2 * Math.PI * 56
  let offset = 0
  return (
    <Panel className={className} id="trips" title="Today's trips"
      sub={o ? `${plural(total, 'trip')} on ${plural(o.routesToday.length, 'route')}` : ' '}>
      <Group gap={24} align="center" wrap="wrap">
        <div style={{ position: 'relative', width: 150, height: 150 }}>
          <svg width="150" height="150" viewBox="0 0 150 150" role="img"
            aria-label={parts.map((p) => `${p.n} ${p.label.toLowerCase()}`).join(', ')}>
            <g transform="rotate(-90 75 75)" fill="none" strokeWidth="18">
              <circle cx="75" cy="75" r="56" stroke="var(--hair)" />
              {total > 0 && parts.map((p) => {
                const len = (p.n / total) * C
                const el = <circle key={p.label} cx="75" cy="75" r="56" stroke={p.color} strokeDasharray={`${len} ${C}`} strokeDashoffset={-offset} />
                offset += len
                return el
              })}
            </g>
          </svg>
          <div style={{ position: 'absolute', inset: 0, display: 'grid', placeItems: 'center', textAlign: 'center' }}>
            <div><Text ff="var(--font-heading)" fz={28} fw={800} lh={1} className="num">{total}</Text><Text size="xs" c="dimmed">trips</Text></div>
          </div>
        </div>
        <Stack gap={10} style={{ flex: 1, minWidth: 140 }}>
          {parts.map((p) => (
            <Group key={p.label} gap={8} wrap="nowrap">
              <span style={{ width: 10, height: 10, borderRadius: '50%', background: p.color, flex: 'none' }} />
              <Text size="sm" style={{ flex: 1 }}>{p.label}</Text>
              <Text size="sm" fw={700} className="num">{p.n}</Text>
            </Group>
          ))}
        </Stack>
      </Group>
    </Panel>
  )
}

function departureStatus(d: Overview['nextDepartures'][number]): { tone: Tone; text: string } {
  if (!d.busRegistration) return { tone: 'warn', text: 'No bus' }
  if (!d.driverName) return { tone: 'warn', text: 'No driver' }
  if (d.boarded > 0) return { tone: 'ok', text: 'Boarding' }
  return { tone: 'info', text: 'Ready' }
}

function Departures({ o, className }: { o: Overview | undefined; className: string }) {
  const today = o?.date
  return (
    <Panel className={className} id="next" title="Next departures" bodyless
      action={<Anchor component={Link} to="/trips" size="sm" fw={600}>All trips →</Anchor>}>
      {o && o.nextDepartures.length === 0 ? (
        <div className="ws-panel-body">
          <div className="empty-state"><IconBus size={32} stroke={1.4} /><Text size="sm">No departures coming up. Add your timetable to create trips.</Text></div>
        </div>
      ) : (
        <div className="ws-scroll">
          <table className="ws-table">
            <thead><tr><th>Time</th><th>Route</th><th>Bus</th><th>Crew</th><th style={{ minWidth: 150 }}>Seats taken</th><th>Status</th></tr></thead>
            <tbody>
              {o?.nextDepartures.map((d) => {
                const status = departureStatus(d)
                const sameDay = today && new Intl.DateTimeFormat('en-CA', { timeZone: 'Africa/Lusaka' }).format(new Date(d.departureAt)) === today
                return (
                  <tr key={d.tripId}>
                    <td><b>{timeOf(d.departureAt)}</b>{!sameDay && <Text span size="xs" c="dimmed" ml={6}>{dayOfDeparture(d.departureAt)}</Text>}</td>
                    <td>{d.routeName}</td>
                    <td>{d.busRegistration ?? <Text span size="sm" c="dimmed">—</Text>}</td>
                    <td>
                      {d.driverName ?? <Text span size="sm" fw={600} c="var(--warn)">No driver</Text>}
                      <Text size="xs" c="dimmed">{d.conductorName ? `Conductor ${d.conductorName}` : 'No conductor'}</Text>
                    </td>
                    <td>
                      <Group gap={10} wrap="nowrap">
                        <Meter value={d.sold} max={d.seats} label={`${d.sold} of ${d.seats} seats taken`} />
                        <Text span size="xs" c="dimmed" miw={44}>{d.sold}/{d.seats}</Text>
                      </Group>
                    </td>
                    <td><Pill tone={status.tone}>{status.text}</Pill></td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      )}
    </Panel>
  )
}

function RouteLoads({ o, className }: { o: Overview | undefined; className: string }) {
  const routes = [...(o?.routesToday ?? [])].sort((a, b) => b.sold / (b.seats || 1) - a.sold / (a.seats || 1))
  return (
    <Panel className={className} id="routes" title="Seats sold by route, today" sub="Share of seats sold on today's trips">
      {routes.length === 0 ? <Text size="sm" c="dimmed">No trips today.</Text> : (
        <Stack gap={14}>
          {routes.map((r) => {
            const pct = r.seats ? Math.round((r.sold / r.seats) * 100) : 0
            return (
              <div key={r.routeName}>
                <Group justify="space-between" mb={6} wrap="nowrap">
                  <Text size="sm" truncate>{r.routeName} <Text span size="xs" c="dimmed">· {plural(r.trips, 'trip')}</Text></Text>
                  <Text size="sm" fw={700} className="num">{pct}%</Text>
                </Group>
                <Meter value={r.sold} max={r.seats} large label={`${r.sold} of ${r.seats} seats sold`} />
              </div>
            )
          })}
        </Stack>
      )}
    </Panel>
  )
}

function Takings({ c, className }: { c: NonNullable<Overview['channelsToday']>; className: string }) {
  const tickets = c.counterCashTickets + c.counterMobileTickets + c.onlineTickets
  const amount = c.counterCash + c.counterMobile + c.online
  return (
    <Panel className={className} id="takings" title="Takings today" sub="By sales channel and payment" bodyless
      foot={c.onlineTickets > 0 && <>Commission to TransitHub on today's online tickets: <b className="num" style={{ color: 'var(--ink)' }}>{kwacha(c.commission)}</b></>}>
      <table className="ws-table">
        <thead><tr><th>Channel</th><th className="right">Tickets</th><th className="right">Amount</th></tr></thead>
        <tbody>
          <tr><td>Counter · cash</td><td className="right">{c.counterCashTickets}</td><td className="right">{kwacha(c.counterCash)}</td></tr>
          <tr><td>Counter · mobile money</td><td className="right">{c.counterMobileTickets}</td><td className="right">{kwacha(c.counterMobile)}</td></tr>
          <tr><td>Online (TransitHub)</td><td className="right">{c.onlineTickets}</td><td className="right">{kwacha(c.online)}</td></tr>
        </tbody>
        <tfoot><tr><td>Total</td><td className="right">{tickets}</td><td className="right">{kwacha(amount)}</td></tr></tfoot>
      </table>
    </Panel>
  )
}
