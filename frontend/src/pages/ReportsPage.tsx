import { useState } from 'react'
import { Alert, Button, Group, Paper, SegmentedControl, SimpleGrid, Stack, Table, Text, TextInput } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { IconArmchair, IconCash, IconChartBar, IconDownload, IconReceiptRefund, IconTicket, IconUserX } from '@tabler/icons-react'
import { api } from '../api/client'
import { ApiError, useMe } from '../components/common'
import { LoadBar, PageHeader, StatTile } from '../components/PageHeader'
import { kwacha, kwachaShort, zambiaToday } from '../lib/ticketing'
import { toCsv } from '../lib/reports'

/**
 * Sales reports and analytics (Release 2): takings, tickets, how full the buses ran,
 * no-shows and refunds over a period, by day, route, office, agent, payment and journey,
 * with a spreadsheet (CSV) download of each table.
 */
const minus = (iso: string, days: number) => {
  const d = new Date(iso + 'T12:00:00Z'); d.setUTCDate(d.getUTCDate() - days); return d.toISOString().slice(0, 10)
}
const paymentLabel: Record<string, string> = { CASH: 'Cash', MTN_MOMO: 'MTN MoMo', AIRTEL_MONEY: 'Airtel Money', ZAMTEL_MONEY: 'Zamtel Money' }
const pct = (a: number, b: number) => (b ? Math.round((a / b) * 100) : 0)

function download(name: string, rows: (string | number)[][]) {
  const blob = new Blob([toCsv(rows)], { type: 'text/csv;charset=utf-8' })
  const a = document.createElement('a')
  a.href = URL.createObjectURL(blob); a.download = name; a.click()
  URL.revokeObjectURL(a.href)
}

export function ReportsPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const today = zambiaToday()
  const [preset, setPreset] = useState('30')
  const [range, setRange] = useState({ from: minus(today, 29), to: today })
  const report = useQuery({ queryKey: ['report', range.from, range.to], queryFn: () => api.report(token, range.from, range.to), enabled: can('sales.view') })
  const r = report.data
  const pick = (v: string) => { setPreset(v); if (v !== 'custom') setRange({ from: minus(today, Number(v) - 1), to: today }) }
  const maxDay = Math.max(1, ...(r?.byDay.map((d) => d.takings) ?? [1]))
  const slug = `${range.from}_to_${range.to}`

  if (!can('sales.view')) return <Alert color="red">Reports are for managers and supervisors.</Alert>
  return (
    <Stack gap="lg">
      <PageHeader icon={IconChartBar} section="Insights" title="Reports"
        description="How your company is doing: takings, tickets, how full the buses ran, and where sales come from."
        actions={<SegmentedControl value={preset} onChange={pick} data={[{ value: '7', label: '7 days' }, { value: '30', label: '30 days' }, { value: '90', label: '90 days' }, { value: 'custom', label: 'Custom' }]} />} />
      {preset === 'custom' && (
        <Group>
          <TextInput type="date" label="From" value={range.from} max={range.to} onChange={(e) => e.currentTarget.value && setRange({ ...range, from: e.currentTarget.value })} />
          <TextInput type="date" label="To" value={range.to} min={range.from} max={today} onChange={(e) => e.currentTarget.value && setRange({ ...range, to: e.currentTarget.value })} />
        </Group>
      )}
      {report.error && <ApiError error={report.error} />}

      <SimpleGrid cols={{ base: 1, xs: 2, lg: 3, xl: 6 }} spacing="md">
        <StatTile icon={IconCash} tone="amber" label="Takings" value={r ? kwachaShort(r.totals.takings) : '–'} hint={r ? `Net of refunds ${kwachaShort(r.totals.net)}` : ' '} />
        <StatTile icon={IconTicket} label="Tickets sold" value={r?.totals.tickets ?? '–'} hint={r?.totals.averageFare != null ? `Average fare ${kwacha(r.totals.averageFare)}` : ' '} />
        <StatTile icon={IconArmchair} tone="sky" label="Seats filled" value={r ? `${pct(r.totals.seatsSold, r.totals.seatsOffered)}%` : '–'} hint={r ? `${r.totals.seatsSold} of ${r.totals.seatsOffered} on ${r.totals.trips} trips` : ' '} />
        <StatTile icon={IconCash} tone="navy" label="Mobile money" value={r ? `${pct(r.totals.mobileMoney, r.totals.takings)}%` : '–'} hint={r ? `${kwachaShort(r.totals.mobileMoney)} of takings` : ' '} />
        <StatTile icon={IconUserX} tone="red" label="No-shows" value={r ? `${pct(r.totals.noShows, r.totals.noShows + r.totals.boarded)}%` : '–'} hint={r ? `${r.totals.noShows} passengers did not board` : ' '} />
        <StatTile icon={IconReceiptRefund} tone="amber" label="Refunds paid" value={r ? kwachaShort(r.totals.refundsPaid) : '–'} hint={r ? `${r.totals.cancelledTickets} tickets cancelled · ${r.totals.tripsCancelled} trips cancelled` : ' '} />
      </SimpleGrid>

      <Paper className="panel" radius="lg" p="lg">
        <Group justify="space-between" mb="md">
          <Text fw={700}>Takings by day</Text>
          {r && <Button size="xs" variant="subtle" leftSection={<IconDownload size={14} />} onClick={() => download(`takings_by_day_${slug}.csv`,
            [['Date', 'Tickets', 'Takings (ZMW)'], ...r.byDay.map((d) => [d.date, d.tickets, d.takings.toFixed(2)])])}>CSV</Button>}
        </Group>
        <div className="day-chart">
          {r?.byDay.map((d) => (
            <div key={d.date} className="day-col" title={`${d.date}: ${d.tickets} tickets, ${kwacha(d.takings)}`}>
              <div className="day-bar" style={{ height: `${Math.max(2, (d.takings / maxDay) * 150)}px` }} />
            </div>
          ))}
        </div>
        {r && <Group justify="space-between" mt={6}><Text size="xs" c="dimmed">{r.from}</Text><Text size="xs" c="dimmed">{r.to}</Text></Group>}
      </Paper>

      <div className="overview-grid">
        <ReportTable title="By route" csv={r && (() => download(`by_route_${slug}.csv`, [['Route', 'Trips', 'Tickets', 'Takings (ZMW)', 'Seats sold', 'Seats offered'],
          ...r.byRoute.map((x) => [x.route, x.trips, x.tickets, x.takings.toFixed(2), x.seatsSold, x.seatsOffered])]))}
          head={['Route', 'Trips', 'Tickets', 'Takings', 'Seats filled']}
          rows={r?.byRoute.map((x) => [x.route, x.trips, x.tickets, kwacha(x.takings),
            <div key="l" style={{ minWidth: 110 }}><Text size="xs">{pct(x.seatsSold, x.seatsOffered)}%</Text><LoadBar sold={x.seatsSold} seats={x.seatsOffered} /></div>])} />
        <ReportTable title="Most popular journeys" csv={r && (() => download(`journeys_${slug}.csv`, [['From', 'To', 'Tickets', 'Takings (ZMW)'],
          ...r.topJourneys.map((x) => [x.from, x.to, x.tickets, x.takings.toFixed(2)])]))}
          head={['Journey', 'Tickets', 'Takings']}
          rows={r?.topJourneys.map((x) => [`${x.from} → ${x.to}`, x.tickets, kwacha(x.takings)])} />
        <ReportTable title="By agent" csv={r && (() => download(`by_agent_${slug}.csv`, [['Agent', 'Shifts', 'Tickets', 'Takings (ZMW)', 'Cash difference (ZMW)'],
          ...r.byAgent.map((x) => [x.agent, x.shifts, x.tickets, x.takings.toFixed(2), x.cashDifference.toFixed(2)])]))}
          head={['Agent', 'Shifts', 'Tickets', 'Takings', 'Cash over/short']}
          rows={r?.byAgent.map((x) => [x.agent, x.shifts, x.tickets, kwacha(x.takings),
            <Text key="d" size="sm" c={x.cashDifference < 0 ? 'red' : x.cashDifference > 0 ? 'orange' : 'dimmed'}>{x.cashDifference === 0 ? 'Exact' : kwacha(x.cashDifference)}</Text>])} />
        <Stack gap="lg">
          <ReportTable title="Counter and online" head={['Sold', 'Tickets', 'Takings', 'TransitHub commission']}
            rows={r?.byChannel.map((x) => [x.channel === 'ONLINE' ? 'Online (TransitHub)' : 'Ticket offices', x.tickets, kwacha(x.takings),
              x.channel === 'ONLINE' ? kwacha(x.commission) : '–'])} />
          <ReportTable title="By ticket office" csv={r && (() => download(`by_office_${slug}.csv`, [['Office', 'Tickets', 'Takings (ZMW)'],
            ...r.byOffice.map((x) => [x.name, x.tickets, x.takings.toFixed(2)])]))}
            head={['Office', 'Tickets', 'Takings']} rows={r?.byOffice.map((x) => [x.name, x.tickets, kwacha(x.takings)])} />
          <ReportTable title="By payment" csv={r && (() => download(`by_payment_${slug}.csv`, [['Payment', 'Tickets', 'Takings (ZMW)'],
            ...r.byPayment.map((x) => [paymentLabel[x.name] ?? x.name, x.tickets, x.takings.toFixed(2)])]))}
            head={['Payment', 'Tickets', 'Takings']} rows={r?.byPayment.map((x) => [paymentLabel[x.name] ?? x.name, x.tickets, kwacha(x.takings)])} />
        </Stack>
      </div>
      <CommissionCard token={token} />
    </Stack>
  )
}

/** What the company owes TransitHub for a month's online tickets (R3-7): commission less reversals. */
function CommissionCard({ token }: { token: string }) {
  const [month, setMonth] = useState(() => zambiaToday().slice(0, 7))
  const s = useQuery({ queryKey: ['commission-statement', month], queryFn: () => api.commissionStatement(token, month) })
  const t = s.data?.totals
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group justify="space-between" mb="sm" wrap="wrap">
        <div><Text fw={700}>TransitHub commission</Text>
          <Text size="sm" c="dimmed">On online tickets only, at {s.data ? `${s.data.ratePercentNow}%` : 'your rate'}; reversed when a refund is paid. Ticket money went straight to your account.</Text></div>
        <TextInput type="month" value={month} onChange={(e) => e.currentTarget.value && setMonth(e.currentTarget.value)} />
      </Group>
      {s.error && <ApiError error={s.error} />}
      {t && (
        <SimpleGrid cols={{ base: 2, md: 4 }} spacing="md">
          <div><Text size="xs" c="dimmed">Online tickets</Text><Text fw={700}>{t.onlineTickets} · {kwacha(t.onlineTakings)}</Text></div>
          <div><Text size="xs" c="dimmed">Commission</Text><Text fw={700}>{kwacha(t.commission)}</Text></div>
          <div><Text size="xs" c="dimmed">Reversed ({t.refunds} refund{t.refunds === 1 ? '' : 's'})</Text><Text fw={700}>{kwacha(t.reversed)}</Text></div>
          <div><Text size="xs" c="dimmed">Due to TransitHub</Text><Text fw={800} size="lg">{kwacha(t.netDue)}</Text></div>
        </SimpleGrid>
      )}
    </Paper>
  )
}

function ReportTable({ title, head, rows, csv }: { title: string; head: string[]; rows: React.ReactNode[][] | undefined; csv?: (() => void) | undefined }) {
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group justify="space-between" mb="sm">
        <Text fw={700}>{title}</Text>
        {csv && <Button size="xs" variant="subtle" leftSection={<IconDownload size={14} />} onClick={csv}>CSV</Button>}
      </Group>
      <Table.ScrollContainer minWidth={380}>
        <Table verticalSpacing={6}>
          <Table.Thead><Table.Tr>{head.map((h) => <Table.Th key={h}>{h}</Table.Th>)}</Table.Tr></Table.Thead>
          <Table.Tbody>
            {rows?.map((row, i) => <Table.Tr key={i}>{row.map((cell, j) => <Table.Td key={j}>{cell}</Table.Td>)}</Table.Tr>)}
          </Table.Tbody>
        </Table>
      </Table.ScrollContainer>
      {rows?.length === 0 && <Text size="sm" c="dimmed">No sales in this period.</Text>}
    </Paper>
  )
}
