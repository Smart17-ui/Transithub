import { useState } from 'react'
import { Alert, Badge, Button, Group, Paper, Stack, Table, Text, TextInput, UnstyledButton } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { PageHeader } from '../components/PageHeader'
import { IconBus, IconUsers } from '@tabler/icons-react'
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
  const { can } = useMe(token)
  const [day, setDay] = useState(zambiaToday())
  const trips = useQuery({ queryKey: ['trips', day], queryFn: () => api.trips(token, day, day) })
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
          {(trips.data ?? []).filter((t) => t.status !== 'CANCELLED').map((t) => (
            <UnstyledButton key={t.id} onClick={() => setTrip(t)} className={`trip-pick${trip?.id === t.id ? ' trip-pick-active' : ''}`} style={{ width: 'auto' }}>
              <Text fw={700}>{timeOf(t.departureAt)} <Text span size="xs" c="dimmed">{t.routeName}</Text></Text>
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
  const tickets = useQuery({ queryKey: ['trip-tickets', trip.id], queryFn: () => api.tripTickets(token, trip.id), refetchInterval: 20_000 })
  const [search, setSearch] = useState('')
  const board = useMutation({ mutationFn: (t: Ticket) => api.board(token, t.id), onSuccess: () => qc.invalidateQueries({ queryKey: ['trip-tickets', trip.id] }) })
  const depart = useMutation({ mutationFn: () => api.departTrip(token, trip.id), onSuccess: () => { qc.invalidateQueries({ queryKey: ['trip-tickets', trip.id] }); onDeparted() } })
  const live = (tickets.data ?? []).filter((t) => t.status !== 'MOVED')
  const shown = live.filter((t) => !search.trim() || t.reference.toLowerCase().includes(search.trim().toLowerCase())
    || String(t.seatNumber) === search.trim() || t.passengerName.toLowerCase().includes(search.trim().toLowerCase()))
  const onBoard = live.filter((t) => t.status === 'BOARDED').length
  const expected = live.filter((t) => t.status === 'ISSUED' || t.status === 'BOARDED').length
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group justify="space-between" mb="sm" wrap="wrap">
        <div>
          <Text fw={800} size="lg">{timeOf(trip.departureAt)} {trip.routeName}</Text>
          <Text size="sm" c="dimmed">{trip.busRegistration ? `Bus ${trip.busRegistration}` : trip.busTypeName} · {new Date(trip.departureAt).toLocaleDateString('en-GB', { timeZone: 'Africa/Lusaka' })}</Text>
        </div>
        <Text fw={700}>{onBoard} of {expected} on board</Text>
      </Group>
      <Group className="no-print" mb="sm" wrap="wrap">
        <TextInput placeholder="Ticket number, seat or name" value={search} onChange={(e) => setSearch(e.currentTarget.value)} w={280} />
        <Button variant="default" radius="xl" onClick={() => window.print()}>Print passenger list</Button>
        {trip.status === 'SCHEDULED' && <Button color="orange" radius="xl" loading={depart.isPending} onClick={() => depart.mutate()}>Bus has left</Button>}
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
  )
}
