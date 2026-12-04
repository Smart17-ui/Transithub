import { useState } from 'react'
import { Alert, Badge, Button, Group, Paper, Stack, Table, Text, TextInput, UnstyledButton } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { PageHeader } from '../components/PageHeader'
import { Kpi, KpiStrip, Meter } from '../components/Panels'
import { IconBus, IconUsers } from '@tabler/icons-react'
import { LIVE } from '../lib/live'
import { api } from '../api/client'
import type { Ticket, TripSummary } from '../api/types'
import { ApiError, useMe } from '../components/common'
import { timeOf } from './CounterPage'

/**
 * Boarding (Release 2 §5.7, R2-8): the conductor ticks passengers on by seat or ticket
 * number, prints the manifest as a fallback, and marks the bus departed.
 */
const zambiaToday = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Africa/Lusaka' }).format(new Date())
const statusBadge: Record<string, { label: string; color: string }> = {
  ISSUED: { label: 'Not yet on', color: 'blue' }, BOARDED: { label: 'On board', color: 'green' },
  NO_SHOW: { label: 'No-show', color: 'orange' }, CANCELLED: { label: 'Cancelled', color: 'gray' }, MOVED: { label: 'Moved', color: 'gray' },
}

export function BoardingPage({ token }: { token: string }) {
  const { can, me } = useMe(token)
  const [day, setDay] = useState(zambiaToday())
  const trips = useQuery({ queryKey: ['trips', day], queryFn: () => api.trips(token, day, day), ...LIVE })
  const [trip, setTrip] = useState<TripSummary | null>(null)
  if (!can('boarding.manage') && !can('trip.manage')) return <Alert color="red">Boarding is for conductors.</Alert>
  return (
    <Stack gap="lg">
      <PageHeader icon={IconBus} section="Ticket office" title="Boarding"
        description="Tick passengers on by seat, ticket number or name. Print the passenger list if there is no signal." />
      <Paper className="panel no-print" radius="lg" p="lg">
        <Group justify="space-between" mb="sm">
          <Text fw={700}>Trip</Text>
          <TextInput type="date" size="xs" value={day} onChange={(e) => { if (e.currentTarget.value) { setDay(e.currentTarget.value); setTrip(null) } }} />
        </Group>
        <Group gap="xs">
          {(trips.data ?? []).filter((t) => t.status !== 'CANCELLED')
            // The conductor's own trips first.
            .sort((a, b) => Number(b.conductorId === me?.userId) - Number(a.conductorId === me?.userId))
            .map((t) => (
            <UnstyledButton key={t.id} onClick={() => setTrip(t)} className={`trip-pick${trip?.id === t.id ? ' trip-pick-active' : ''}`} style={{ width: 'auto' }}>
              <Text fw={700}>{timeOf(t.departureAt)} <Text span size="xs" c="dimmed">{t.routeName}</Text></Text>
              {t.conductorId && t.conductorId === me?.userId && <Badge size="xs" variant="light" color="teal">Your trip</Badge>}
            </UnstyledButton>
          ))}
          {trips.data?.length === 0 && <Text size="sm" c="dimmed">No trips on this day.</Text>}
        </Group>
      </Paper>
      {trip ? <Manifest key={trip.id} token={token} trip={trip} onDeparted={() => trips.refetch()} />
        : <div className="empty-state no-print"><IconUsers size={36} stroke={1.3} /><Text fw={600}>Choose a trip to see its passengers</Text></div>}
    </Stack>
  )
}

function Manifest({ token, trip, onDeparted }: { token: string; trip: TripSummary; onDeparted: () => void }) {
  const qc = useQueryClient()
  const tickets = useQuery({ queryKey: ['trip-tickets', trip.id], queryFn: () => api.tripTickets(token, trip.id), ...LIVE })
  const [search, setSearch] = useState('')
  const board = useMutation({ mutationFn: (t: Ticket) => api.board(token, t.id), onSuccess: () => qc.invalidateQueries({ queryKey: ['trip-tickets', trip.id] }) })
  const depart = useMutation({ mutationFn: () => api.departTrip(token, trip.id), onSuccess: () => { qc.invalidateQueries({ queryKey: ['trip-tickets', trip.id] }); onDeparted() } })
  const live = (tickets.data ?? []).filter((t) => t.status !== 'MOVED')
  const shown = live.filter((t) => !search.trim() || t.reference.toLowerCase().includes(search.trim().toLowerCase())
    || String(t.seatNumber) === search.trim() || t.passengerName.toLowerCase().includes(search.trim().toLowerCase()))
  const onBoard = live.filter((t) => t.status === 'BOARDED').length
  const expected = live.filter((t) => t.status === 'ISSUED' || t.status === 'BOARDED').length
  const noShows = live.filter((t) => t.status === 'NO_SHOW').length
  // A seat sold for two stretches of the journey is one seat (segment selling).
  const seatsTaken = new Set(live.filter((t) => t.status !== 'CANCELLED').map((t) => t.seatNumber)).size
  const blocked = trip.status === 'SCHEDULED' && trip.notReady.length > 0
  return (
    <Stack gap="lg">
    <KpiStrip label="This trip">
      <Kpi label="On board" value={tickets.data ? onBoard : '–'} hint={`of ${expected} passenger${expected === 1 ? '' : 's'}`} />
      <Kpi label="Still to come" value={tickets.data ? expected - onBoard : '–'} warn={trip.status === 'SCHEDULED' && expected - onBoard > 0 && new Date(trip.departureAt) <= new Date()} hint={`${noShows} no-show${noShows === 1 ? '' : 's'}`} />
      <Kpi label="Seats free" value={tickets.data ? Math.max(0, trip.seatCount - seatsTaken) : '–'} hint={`${seatsTaken} of ${trip.seatCount} seats taken`} />
    </KpiStrip>
    <Paper className="panel" radius="lg" p="lg">
      <Group justify="space-between" mb="sm" wrap="wrap">
        <div>
          <Text fw={800} size="lg">{timeOf(trip.departureAt)} {trip.routeName}</Text>
          <Text size="sm" c="dimmed">{trip.busRegistration ? `Bus ${trip.busRegistration}` : trip.busTypeName} · {trip.driverName ? `Driver ${trip.driverName}` : 'No driver yet'} · {trip.conductorName ? `Conductor ${trip.conductorName}` : 'No conductor'} · {new Date(trip.departureAt).toLocaleDateString('en-GB', { timeZone: 'Africa/Lusaka' })}</Text>
        </div>
        <Group gap={10} wrap="nowrap" w={220}>
          <Meter value={onBoard} max={Math.max(1, expected)} large label={`${onBoard} of ${expected} on board`} />
          <Text size="sm" fw={700} className="num">{onBoard}/{expected}</Text>
        </Group>
      </Group>
      {blocked && <Alert color="orange" variant="light" mb="sm">This trip can’t leave yet: {trip.notReady.join(', ')}. Ask your operations manager to put it right.</Alert>}
      <Group className="no-print" mb="sm" wrap="wrap">
        <TextInput placeholder="Ticket number, seat or name" value={search} onChange={(e) => setSearch(e.currentTarget.value)} w={280} />
        <Button variant="default" radius="xl" onClick={() => window.print()}>Print passenger list</Button>
        {trip.status === 'SCHEDULED' && <Button color="orange" radius="xl" disabled={blocked} loading={depart.isPending} onClick={() => depart.mutate()}>Bus has left</Button>}
      </Group>
      {(board.error ?? depart.error) && <ApiError error={(board.error ?? depart.error)!} />}
      <Table verticalSpacing="xs">
        <Table.Thead><Table.Tr><Table.Th>Seat</Table.Th><Table.Th>Passenger</Table.Th><Table.Th>Journey</Table.Th><Table.Th>Ticket</Table.Th><Table.Th>Status</Table.Th><Table.Th className="no-print" /></Table.Tr></Table.Thead>
        <Table.Tbody>
          {shown.map((t) => (
            <Table.Tr key={t.id}>
              <Table.Td fw={800}>{t.seatNumber}</Table.Td>
              <Table.Td>{t.passengerName}{t.passengerType === 'CHILD' && <Text span size="xs" c="dimmed"> (child)</Text>}</Table.Td>
              <Table.Td><Text size="sm">{t.fromStop} → {t.toStop}</Text></Table.Td>
              <Table.Td><Text size="xs" ff="monospace">{t.reference}</Text></Table.Td>
              <Table.Td><Badge variant="light" color={statusBadge[t.status]?.color}>{statusBadge[t.status]?.label ?? t.status}</Badge></Table.Td>
              <Table.Td className="no-print" ta="right">
                {(t.status === 'ISSUED' || t.status === 'NO_SHOW') && <Button size="xs" color="teal" radius="xl" onClick={() => board.mutate(t)}>On board</Button>}
              </Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
      {live.length === 0 && <Text c="dimmed" size="sm">No tickets sold for this trip yet.</Text>}
    </Paper>
    </Stack>
  )
}
