import { useMemo, useState } from 'react'
import { Anchor, Badge, Button, Group, Paper, Select, SegmentedControl, Stack, Table, Text, TextInput } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { IconDownload, IconReceipt, IconSearch } from '@tabler/icons-react'
import { LIVE } from '../lib/live'
import { api } from '../api/client'
import { ApiError, useMe } from '../components/common'
import { PageHeader } from '../components/PageHeader'
import { Kpi, KpiStrip } from '../components/Panels'
import { kwacha, timeOf, zambiaToday } from '../lib/ticketing'
import { toCsv } from '../lib/reports'

/**
 * Tickets sold (Release 2): every ticket with who sold it, at which office, how it was paid
 * and what happened to it. Supervisors and managers see everyone's sales; an agent sees
 * only their own ("My sales").
 */
const minus = (iso: string, days: number) => {
  const d = new Date(iso + 'T12:00:00Z'); d.setUTCDate(d.getUTCDate() - days); return d.toISOString().slice(0, 10)
}
const paymentLabel: Record<string, string> = { CASH: 'Cash', MTN_MOMO: 'MTN MoMo', AIRTEL_MONEY: 'Airtel Money', ZAMTEL_MONEY: 'Zamtel Money', MOVED: 'Moved' }
const statusBadge: Record<string, { label: string; color: string }> = {
  ISSUED: { label: 'Valid', color: 'blue' }, BOARDED: { label: 'Boarded', color: 'green' }, NO_SHOW: { label: 'No-show', color: 'orange' },
  CANCELLED: { label: 'Cancelled', color: 'red' }, MOVED: { label: 'Moved', color: 'gray' },
}
const dayTime = (iso: string) => new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' }).format(new Date(iso))

export function TicketsPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const everyone = can('sales.view')
  const today = zambiaToday()
  const [period, setPeriod] = useState('1')
  const [status, setStatus] = useState<string | null>(null)
  const [agent, setAgent] = useState<string | null>(null)
  const [office, setOffice] = useState<string | null>(null)
  const [text, setText] = useState('')
  const from = minus(today, Number(period) - 1)
  const tickets = useQuery({
    queryKey: ['tickets', from, today, status],
    queryFn: () => api.searchTickets(token, { from, to: today, status: status ?? undefined }),
    ...LIVE,
  })
  const all = tickets.data ?? []
  const agents = useMemo(() => [...new Map(all.filter((t) => t.soldById).map((t) => [t.soldById!, t.soldBy])).entries()], [all])
  const offices = useMemo(() => [...new Map(all.filter((t) => t.officeId).map((t) => [t.officeId!, t.officeName ?? ''])).entries()], [all])
  const needle = text.trim().toLowerCase().replace(/\s/g, '')
  const shown = all.filter((t) => (!agent || t.soldById === agent) && (!office || t.officeId === office)
    && (!needle || t.reference.toLowerCase().includes(needle) || t.passengerName.toLowerCase().replace(/\s/g, '').includes(needle)
        || (t.passengerPhone ?? '').replace(/\s/g, '').includes(needle)))
  const paid = shown.filter((t) => t.paymentMethod !== 'MOVED')
  const takings = paid.reduce((sum, t) => sum + t.price, 0)
  const cash = paid.filter((t) => t.paymentMethod === 'CASH').reduce((sum, t) => sum + t.price, 0)
  const travelled = shown.filter((t) => t.status === 'BOARDED').length
  const noShows = shown.filter((t) => t.status === 'NO_SHOW').length
  const cancelled = shown.filter((t) => t.status === 'CANCELLED').length

  const exportCsv = () => {
    const blob = new Blob([toCsv([['Sold', 'Ticket', 'Passenger', 'Phone', 'From', 'To', 'Departs', 'Seat', 'Price (ZMW)', 'Payment', 'Reference', 'Sold by', 'Office', 'Status'],
      ...shown.map((t) => [t.soldAt, t.reference, t.passengerName, t.passengerPhone ?? '', t.fromStop, t.toStop, t.departsFromStopAt,
        t.seatNumber, t.price.toFixed(2), paymentLabel[t.paymentMethod] ?? t.paymentMethod, t.paymentReference ?? '', t.soldBy, t.officeName ?? '', t.status])])],
    { type: 'text/csv;charset=utf-8' })
    const a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = `tickets_${from}_to_${today}.csv`; a.click(); URL.revokeObjectURL(a.href)
  }

  return (
    <Stack gap="lg">
      <PageHeader icon={IconReceipt} section="Ticket office" title={everyone ? 'Tickets sold' : 'My sales'}
        description={everyone ? 'Every ticket, who sold it, at which office, how it was paid and whether the passenger travelled.'
          : 'The tickets you have sold. Open one to reprint it or cancel it for a passenger.'}
        actions={<SegmentedControl value={period} onChange={setPeriod} data={[{ value: '1', label: 'Today' }, { value: '7', label: '7 days' }, { value: '30', label: '30 days' }]} />} />

      <KpiStrip label="Totals for the tickets shown">
        <Kpi label="Tickets" value={tickets.data ? shown.length : '–'} hint={period === '1' ? 'Sold today' : `Sold in the last ${period} days`} />
        <Kpi label="Takings" value={tickets.data ? kwacha(takings) : '–'} hint={`Cash ${kwacha(cash)} · Mobile money ${kwacha(takings - cash)}`} />
        <Kpi label="Travelled" value={tickets.data ? travelled : '–'} hint={`${noShows} no-show${noShows === 1 ? '' : 's'}`} />
        <Kpi label="Cancelled" value={tickets.data ? cancelled : '–'} warn={cancelled > 0} hint="Refund asked for or paid" />
      </KpiStrip>

      <Paper className="panel" radius="lg" p="md">
        <Group gap="sm" wrap="wrap" align="flex-end">
          <TextInput leftSection={<IconSearch size={16} />} placeholder="Ticket number, name or phone" value={text}
            onChange={(e) => setText(e.currentTarget.value)} w={260} />
          {everyone && <Select placeholder="All agents" clearable data={agents.map(([value, label]) => ({ value, label }))} value={agent} onChange={setAgent} w={190} />}
          {everyone && <Select placeholder="All offices" clearable data={offices.map(([value, label]) => ({ value, label }))} value={office} onChange={setOffice} w={190} />}
          <Select placeholder="Any status" clearable value={status} onChange={setStatus} w={160}
            data={Object.entries(statusBadge).map(([value, s]) => ({ value, label: s.label }))} />
          <Group gap="md" ml="auto">
            <Text size="sm"><b>{shown.length}</b> ticket{shown.length === 1 ? '' : 's'} · <b>{kwacha(takings)}</b></Text>
            <Button size="xs" variant="light" leftSection={<IconDownload size={14} />} onClick={exportCsv} disabled={shown.length === 0}>CSV</Button>
          </Group>
        </Group>
      </Paper>

      {tickets.error && <ApiError error={tickets.error} />}
      <Paper className="panel" radius="lg" p="lg">
        <Table.ScrollContainer minWidth={1000}>
          <Table verticalSpacing="xs" highlightOnHover>
            <Table.Thead><Table.Tr>
              <Table.Th>Sold</Table.Th><Table.Th>Ticket</Table.Th><Table.Th>Passenger</Table.Th><Table.Th>Journey</Table.Th>
              <Table.Th>Seat</Table.Th><Table.Th>Price</Table.Th><Table.Th>Payment</Table.Th><Table.Th>Sold by</Table.Th><Table.Th>Status</Table.Th>
            </Table.Tr></Table.Thead>
            <Table.Tbody>
              {shown.map((t) => (
                <Table.Tr key={t.id}>
                  <Table.Td><Text size="sm">{dayTime(t.soldAt)}</Text></Table.Td>
                  <Table.Td><Anchor component={Link} to={`/tickets/${t.id}`} size="sm" ff="monospace" fw={600} style={{ whiteSpace: 'nowrap' }}>{t.reference}</Anchor></Table.Td>
                  <Table.Td><Text size="sm" fw={600}>{t.passengerName}</Text><Text size="xs" c="dimmed">{t.passengerPhone ?? (t.passengerType === 'CHILD' ? 'Child' : '')}</Text></Table.Td>
                  <Table.Td><Text size="sm">{t.fromStop} → {t.toStop}</Text><Text size="xs" c="dimmed">departs {timeOf(t.departsFromStopAt)}, {new Date(t.departsFromStopAt).toLocaleDateString('en-GB', { timeZone: 'Africa/Lusaka', day: 'numeric', month: 'short' })}</Text></Table.Td>
                  <Table.Td fw={700}>{t.seatNumber}</Table.Td>
                  <Table.Td><Text size="sm" fw={600}>{kwacha(t.price)}</Text></Table.Td>
                  <Table.Td><Text size="sm">{paymentLabel[t.paymentMethod] ?? t.paymentMethod}</Text>
                    {t.paymentReference && <Text size="xs" c="dimmed" ff="monospace">{t.paymentReference}</Text>}
                    {t.manualReceiptNumber && <Text size="xs" c="dimmed">Receipt {t.manualReceiptNumber}</Text>}</Table.Td>
                  <Table.Td><Text size="sm">{t.soldBy || '—'}</Text><Text size="xs" c="dimmed">{t.officeName ?? ''}</Text></Table.Td>
                  <Table.Td><Badge variant="light" tt="none" style={{ overflow: 'visible' }} color={statusBadge[t.status]?.color}>{statusBadge[t.status]?.label ?? t.status}</Badge></Table.Td>
                </Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
        </Table.ScrollContainer>
        {tickets.isPending && <Text size="sm" c="dimmed">Loading tickets…</Text>}
        {tickets.data && shown.length === 0 && <Text size="sm" c="dimmed">No tickets match.</Text>}
        {all.length === 500 && <Text size="xs" c="dimmed" mt="sm">Showing the latest 500. Choose a shorter period to see older ones.</Text>}
      </Paper>
    </Stack>
  )
}
