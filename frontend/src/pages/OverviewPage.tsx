import { Badge, Button, Group, Paper, SimpleGrid, Stack, Text } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import {
  IconAlertTriangle, IconArmchair, IconBus, IconCalendarTime, IconCash, IconChevronRight, IconCoin, IconDeviceMobile,
  IconLayoutDashboard, IconReceipt2, IconRoute, IconShieldCheck, IconTicket, IconUsersGroup,
} from '@tabler/icons-react'
import { api } from '../api/client'
import { ApiError, useMe } from '../components/common'
import { LoadBar, PageHeader, StatTile } from '../components/PageHeader'
import { kwacha, kwachaShort, timeOf } from '../lib/ticketing'

/**
 * A bus company's day at a glance (Release 2 workspace): today's trips and how full they
 * are, sales, what is waiting for someone, the next departures and the last seven days.
 */
const dayLabel = (iso: string) => new Intl.DateTimeFormat('en-GB', { weekday: 'short' }).format(new Date(iso + 'T12:00:00Z'))
const dayOfDeparture = (iso: string) => new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', weekday: 'short', day: 'numeric', month: 'short' }).format(new Date(iso))

export function OverviewPage({ token, name }: { token: string; name: string | null }) {
  const { can } = useMe(token)
  const overview = useQuery({ queryKey: ['overview'], queryFn: () => api.overview(token), refetchInterval: 60_000 })
  const o = overview.data
  const firstName = name?.split(' ')[0]
  const hour = Number(new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', hour: 'numeric', hour12: false }).format(new Date()))
  const greeting = hour < 12 ? 'Good morning' : hour < 17 ? 'Good afternoon' : 'Good evening'
  const load = o && o.seatsToday ? Math.round((o.seatsSoldToday / o.seatsToday) * 100) : 0
  const maxTickets = Math.max(1, ...(o?.lastSevenDays.map((d) => d.tickets) ?? [1]))

  const waiting = o ? [
    { show: can('refund.approve') && o.refundsToApprove > 0, to: '/supervisor', icon: IconReceipt2, text: `${o.refundsToApprove} refund${o.refundsToApprove > 1 ? 's' : ''} to approve` },
    { show: can('shift.confirm') && o.cashUpsToCheck > 0, to: '/supervisor', icon: IconShieldCheck, text: `${o.cashUpsToCheck} cash-up${o.cashUpsToCheck > 1 ? 's' : ''} to check` },
    { show: can('ticket.sell') && o.refundsToPay > 0, to: '/counter', icon: IconCash, text: `${o.refundsToPay} approved refund${o.refundsToPay > 1 ? 's' : ''} to pay` },
    { show: can('ticket.cancel') && o.passengersToResolve > 0, to: '/counter', icon: IconAlertTriangle, text: `${o.passengersToResolve} passenger${o.passengersToResolve > 1 ? 's' : ''} of cancelled trips to sort out` },
  ].filter((w) => w.show) : []

  const actions = [
    { show: can('ticket.sell'), to: '/counter', label: 'Sell tickets', icon: IconTicket },
    { show: can('boarding.manage'), to: '/boarding', label: 'Board passengers', icon: IconBus },
    { show: can('trip.manage'), to: '/trips', label: 'Timetable and trips', icon: IconCalendarTime },
    { show: can('network.manage'), to: '/network', label: 'Routes and buses', icon: IconRoute },
    { show: can('fare.manage'), to: '/fares', label: 'Fares', icon: IconCoin },
    { show: can('company-user.manage'), to: '/company/staff', label: 'Your staff', icon: IconUsersGroup },
  ].filter((a) => a.show)

  return (
    <Stack gap="xl">
      <PageHeader icon={IconLayoutDashboard} section={o ? `${o.companyName} · ${o.companyCode}` : 'Overview'}
        title={`${greeting}${firstName ? `, ${firstName}` : ''}`}
        description="Today across your routes, counters and buses. Updates every minute." />
      {overview.error && <ApiError error={overview.error} />}

      <SimpleGrid cols={{ base: 1, xs: 2, lg: 4 }} spacing="md">
        <StatTile icon={IconCalendarTime} label="Trips today" value={o?.tripsToday ?? '–'}
          hint={o ? `${o.tripsDeparted} left · ${o.tripsCancelled} cancelled` : ' '} />
        <StatTile icon={IconArmchair} tone="sky" label="Seats sold today" value={o ? `${load}%` : '–'}
          hint={o ? `${o.seatsSoldToday} of ${o.seatsToday} seats` : ' '} />
        <StatTile icon={IconTicket} tone="navy" label="Tickets sold today" value={o?.ticketsSoldToday ?? '–'}
          hint={o ? `${o.shiftsOpen} counter${o.shiftsOpen === 1 ? '' : 's'} open now` : ' '} />
        {o?.cashToday != null ? (
          <StatTile icon={IconCash} tone="amber" label="Taken today" value={kwachaShort((o.cashToday ?? 0) + (o.mobileMoneyToday ?? 0))}
            hint={<>Cash {kwacha(o.cashToday ?? 0)} · <IconDeviceMobile size={11} style={{ verticalAlign: -1 }} /> {kwacha(o.mobileMoneyToday ?? 0)}</>} />
        ) : (
          <StatTile icon={IconReceipt2} tone="amber" label="Waiting for you" value={waiting.length} hint="Tasks below" />
        )}
      </SimpleGrid>

      <div className="overview-grid">
        <Paper className="panel" radius="lg" p="lg">
          <Group justify="space-between" mb="md">
            <Text fw={700}>Next departures</Text>
            <Button component={Link} to="/trips" variant="subtle" size="xs" rightSection={<IconChevronRight size={14} />}>All trips</Button>
          </Group>
          <Stack gap={4}>
            {o?.nextDepartures.map((d) => (
              <div key={d.tripId} className="departure-row">
                <div className="departure-time">
                  <Text fw={800} size="lg" lh={1}>{timeOf(d.departureAt)}</Text>
                  <Text size="xs" c="dimmed">{dayOfDeparture(d.departureAt)}</Text>
                </div>
                <div style={{ flex: 1, minWidth: 0 }}>
                  <Group justify="space-between" wrap="nowrap" gap="xs">
                    <Text fw={600} size="sm" truncate>{d.routeName}</Text>
                    <Text size="xs" c="dimmed">{d.sold}/{d.seats} seats</Text>
                  </Group>
                  <LoadBar sold={d.sold} seats={d.seats} />
                  <Text size="xs" c="dimmed" mt={4}>{d.busRegistration ? `Bus ${d.busRegistration}` : <Badge size="xs" variant="light" color="orange">No bus assigned</Badge>}</Text>
                </div>
              </div>
            ))}
            {o && o.nextDepartures.length === 0 && (
              <div className="empty-state"><IconBus size={32} stroke={1.4} /><Text size="sm">No departures coming up. Add your timetable to create trips.</Text></div>
            )}
          </Stack>
        </Paper>

        <Stack gap="lg">
          <Paper className="panel" radius="lg" p="lg">
            <Text fw={700} mb="sm">Waiting for you</Text>
            {waiting.length === 0 ? <Text size="sm" c="dimmed">Nothing waiting. All clear.</Text> : (
              <Stack gap={6}>
                {waiting.map((w) => (
                  <Link key={w.text} to={w.to} className="task-row">
                    <span className="task-icon"><w.icon size={16} stroke={1.8} /></span>
                    <Text size="sm" fw={600} style={{ flex: 1 }}>{w.text}</Text>
                    <IconChevronRight size={16} />
                  </Link>
                ))}
              </Stack>
            )}
          </Paper>

          <Paper className="panel" radius="lg" p="lg">
            <Text fw={700} mb="sm">Tickets, last 7 days</Text>
            <div className="spark">
              {o?.lastSevenDays.map((d) => (
                <div key={d.date} className="spark-col" title={`${d.tickets} tickets${d.takings != null ? ` · ${kwacha(d.takings)}` : ''}`}>
                  <Text size="xs" fw={700}>{d.tickets}</Text>
                  <div className="spark-bar" style={{ height: `${Math.max(4, (d.tickets / maxTickets) * 72)}px` }} />
                  <Text size="xs" c="dimmed">{dayLabel(d.date)}</Text>
                </div>
              ))}
            </div>
          </Paper>

          {actions.length > 0 && (
            <Paper className="panel" radius="lg" p="lg">
              <Text fw={700} mb="sm">Go to</Text>
              <SimpleGrid cols={2} spacing="xs">
                {actions.map((a) => (
                  <Button key={a.to} component={Link} to={a.to} variant="light" color="teal" justify="flex-start"
                    leftSection={<a.icon size={16} />} radius="md">{a.label}</Button>
                ))}
              </SimpleGrid>
            </Paper>
          )}
        </Stack>
      </div>
    </Stack>
  )
}
