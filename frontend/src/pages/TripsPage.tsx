import { useState } from 'react'
import {
  Badge, Button, Chip, Group, Modal, Paper, Select, SimpleGrid, Stack, Table, Text, TextInput, Textarea,
} from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { LoadBar, MissingSetup, PageHeader } from '../components/PageHeader'
import { IconCalendarTime } from '@tabler/icons-react'
import { api } from '../api/client'
import type { TripSummary } from '../api/types'
import { ApiError, useMe } from '../components/common'

/**
 * Timetable and trips (Release 2 §5.4): the timetable creates trips 30 days ahead; the
 * manager adds extra trips, puts a bus on each trip, and cancels trips when needed.
 */
const DAYS = ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY']
const short = (d: string) => d.slice(0, 3).charAt(0) + d.slice(1, 3).toLowerCase()
const zambiaToday = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Africa/Lusaka' }).format(new Date())
const timeOf = (iso: string) => new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', hour: '2-digit', minute: '2-digit' }).format(new Date(iso))

export function TripsPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const manage = can('trip.manage')
  return (
    <Stack gap="lg">
      <PageHeader icon={IconCalendarTime} section="Operations" title="Timetable and trips"
        description="Your timetable creates each day’s trips 30 days ahead. Put a bus on a trip, add extra trips, or cancel one; its passengers are told." />
      <Timetables token={token} manage={manage} />
      <Trips token={token} manage={manage} />
    </Stack>
  )
}

function Timetables({ token, manage }: { token: string; manage: boolean }) {
  const qc = useQueryClient()
  const timetables = useQuery({ queryKey: ['timetables'], queryFn: () => api.timetables(token) })
  const routes = useQuery({ queryKey: ['network', 'routes'], queryFn: () => api.routes(token) })
  const types = useQuery({ queryKey: ['network', 'bus-types'], queryFn: () => api.busTypes(token) })
  const [form, setForm] = useState<{ routeId: string | null; departureTime: string; days: string[]; busTypeId: string | null }>(
    { routeId: null, departureTime: '06:00', days: [...DAYS], busTypeId: null })
  const create = useMutation({
    mutationFn: () => api.createTimetable(token, { routeId: form.routeId!, departureTime: form.departureTime, days: form.days, busTypeId: form.busTypeId!, validFrom: zambiaToday() }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['timetables'] }); qc.invalidateQueries({ queryKey: ['trips'] }) },
  })
  const end = useMutation({
    mutationFn: (t: { id: string; version: number }) => api.endTimetable(token, t.id, t.version),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['timetables'] }); qc.invalidateQueries({ queryKey: ['trips'] }) },
  })
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Text fw={700} mb="sm">Timetable</Text>
      {manage && routes.data && types.data && (routes.data.every((r) => !r.active) || types.data.every((t) => !t.active)) && (
        <MissingSetup what={routes.data.every((r) => !r.active)
          ? 'You have no routes yet, so there is nothing to put on the timetable.'
          : 'You have no bus types yet (the seat layout of your buses).'} to="/network" where="Routes and buses" />
      )}
      {manage && (
        <Stack gap="xs" mb="md">
          <Group align="flex-end" wrap="wrap">
            <Select label="Route" w={260} placeholder="Choose a route" nothingFoundMessage="No routes yet" data={(routes.data ?? []).filter((r) => r.active).map((r) => ({ value: r.id, label: r.name }))}
              value={form.routeId} onChange={(v) => setForm({ ...form, routeId: v })} />
            <TextInput label="Departs at" type="time" w={130} value={form.departureTime} onChange={(e) => setForm({ ...form, departureTime: e.currentTarget.value })} />
            <Select label="Bus type" w={220} placeholder="Choose a bus type" data={(types.data ?? []).filter((t) => t.active).map((t) => ({ value: t.id, label: `${t.name} (${t.seatCount})` }))}
              value={form.busTypeId} onChange={(v) => setForm({ ...form, busTypeId: v })} />
          </Group>
          <Chip.Group multiple value={form.days} onChange={(days) => setForm({ ...form, days })}>
            <Group gap={6}>{DAYS.map((d) => <Chip key={d} value={d} size="sm" color="teal">{short(d)}</Chip>)}</Group>
          </Chip.Group>
          <Group><Button color="teal" radius="xl" disabled={!form.routeId || !form.busTypeId || form.days.length === 0 || !form.departureTime}
            loading={create.isPending} onClick={() => create.mutate()}>Add to timetable</Button></Group>
          {create.error && <ApiError error={create.error} />}
        </Stack>
      )}
      {end.error && <ApiError error={end.error} />}
      <Table verticalSpacing="xs">
        <Table.Thead><Table.Tr><Table.Th>Route</Table.Th><Table.Th>Departs</Table.Th><Table.Th>Days</Table.Th><Table.Th>Bus type</Table.Th><Table.Th /></Table.Tr></Table.Thead>
        <Table.Tbody>
          {(timetables.data ?? []).map((t) => (
            <Table.Tr key={t.id} className={t.active ? undefined : 'staff-disabled'}>
              <Table.Td fw={600}>{t.routeName}</Table.Td>
              <Table.Td>{t.departureTime.slice(0, 5)}</Table.Td>
              <Table.Td>{t.days.length === 7 ? 'Every day' : t.days.map((d) => d.charAt(0) + d.slice(1).toLowerCase()).join(', ')}</Table.Td>
              <Table.Td>{t.busTypeName}</Table.Td>
              <Table.Td ta="right">{t.active ? (manage && <Button size="xs" variant="subtle" color="red" onClick={() => end.mutate(t)}>End</Button>)
                : <Badge variant="light" color="gray">Ended {t.validUntil}</Badge>}</Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
      {timetables.data?.length === 0 && <Text c="dimmed" size="sm">Nothing on the timetable yet.</Text>}
    </Paper>
  )
}

function Trips({ token, manage }: { token: string; manage: boolean }) {
  const [day, setDay] = useState(zambiaToday())
  const trips = useQuery({ queryKey: ['trips', day], queryFn: () => api.trips(token, day, day) })
  const buses = useQuery({ queryKey: ['network', 'buses'], queryFn: () => api.buses(token), enabled: manage })
  const routes = useQuery({ queryKey: ['network', 'routes'], queryFn: () => api.routes(token), enabled: manage })
  const types = useQuery({ queryKey: ['network', 'bus-types'], queryFn: () => api.busTypes(token), enabled: manage })
  const qc = useQueryClient()
  const [cancelling, setCancelling] = useState<TripSummary | null>(null)
  const [extra, setExtra] = useState<{ routeId: string | null; time: string; busTypeId: string | null }>({ routeId: null, time: '10:00', busTypeId: null })
  const assign = useMutation({
    mutationFn: ({ trip, busId }: { trip: TripSummary; busId: string }) => api.assignBus(token, trip.id, trip.version, busId),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['trips'] }),
  })
  const addExtra = useMutation({
    mutationFn: () => api.addExtraTrip(token, { routeId: extra.routeId!, departure: `${day}T${extra.time}`, busTypeId: extra.busTypeId! }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['trips'] }),
  })
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group justify="space-between" mb="sm" wrap="wrap">
        <Text fw={700}>Trips</Text>
        <TextInput type="date" value={day} onChange={(e) => e.currentTarget.value && setDay(e.currentTarget.value)} />
      </Group>
      {(assign.error ?? addExtra.error) && <ApiError error={(assign.error ?? addExtra.error)!} />}
      <Table.ScrollContainer minWidth={720}>
        <Table verticalSpacing="xs">
          <Table.Thead><Table.Tr><Table.Th>Departs</Table.Th><Table.Th>Route</Table.Th><Table.Th>Bus</Table.Th><Table.Th>Sold</Table.Th><Table.Th>Status</Table.Th><Table.Th /></Table.Tr></Table.Thead>
          <Table.Tbody>
            {(trips.data ?? []).map((t) => (
              <Table.Tr key={t.id}>
                <Table.Td fw={700}>{timeOf(t.departureAt)}{t.extra && <Badge ml={6} size="xs" variant="light">Extra</Badge>}</Table.Td>
                <Table.Td>{t.routeName}</Table.Td>
                <Table.Td>
                  {manage && t.status === 'SCHEDULED' ? (
                    <Select size="xs" w={200} placeholder={`${t.busTypeName} – choose bus`} value={t.busId}
                      data={(buses.data ?? []).filter((b) => b.active).map((b) => ({ value: b.id, label: `${b.registrationNumber} (${b.seatCount})` }))}
                      onChange={(v) => v && assign.mutate({ trip: t, busId: v })} />
                  ) : <Text size="sm">{t.busRegistration ?? t.busTypeName}</Text>}
                </Table.Td>
                <Table.Td w={140}>
                  <Text size="xs" fw={600}>{t.ticketsSold} / {t.seatCount}</Text>
                  <LoadBar sold={t.ticketsSold} seats={t.seatCount} />
                </Table.Td>
                <Table.Td>
                  {t.status === 'SCHEDULED' && new Date(t.departureAt) <= new Date()
                    ? <><Badge variant="light" color="orange">Departure time passed</Badge>
                        <Text size="xs" c="dimmed">The conductor hasn't marked it departed yet; TransitHub does it 2 hours after departure.</Text></>
                    : <Badge variant="light" color={t.status === 'CANCELLED' ? 'red' : t.status === 'SCHEDULED' ? 'blue' : 'gray'}>
                        {t.status === 'SCHEDULED' ? 'Scheduled' : t.status === 'CANCELLED' ? 'Cancelled' : t.status === 'DEPARTED' ? 'Departed' : 'Completed'}
                      </Badge>}
                  {t.departureRecordedBySystem && <Text size="xs" c="orange">Departure not recorded by the conductor</Text>}
                  {t.cancelReason && <Text size="xs" c="dimmed">{t.cancelReason}</Text>}
                </Table.Td>
                <Table.Td ta="right">{manage && t.status === 'SCHEDULED' &&
                  <Button size="xs" variant="subtle" color="red" onClick={() => setCancelling(t)}>Cancel trip</Button>}</Table.Td>
              </Table.Tr>
            ))}
          </Table.Tbody>
        </Table>
      </Table.ScrollContainer>
      {trips.data?.length === 0 && <Text c="dimmed" size="sm">No trips on this day.</Text>}
      {manage && (
        <SimpleGrid cols={{ base: 1, sm: 4 }} mt="md" spacing="xs" verticalSpacing="xs">
          <Select size="xs" placeholder="Extra trip: route" data={(routes.data ?? []).filter((r) => r.active).map((r) => ({ value: r.id, label: r.name }))}
            value={extra.routeId} onChange={(v) => setExtra({ ...extra, routeId: v })} />
          <TextInput size="xs" type="time" value={extra.time} onChange={(e) => setExtra({ ...extra, time: e.currentTarget.value })} />
          <Select size="xs" placeholder="Bus type" data={(types.data ?? []).filter((t) => t.active).map((t) => ({ value: t.id, label: t.name }))}
            value={extra.busTypeId} onChange={(v) => setExtra({ ...extra, busTypeId: v })} />
          <Button size="xs" color="teal" radius="xl" disabled={!extra.routeId || !extra.busTypeId} loading={addExtra.isPending}
            onClick={() => addExtra.mutate()}>Add extra trip on this day</Button>
        </SimpleGrid>
      )}
      {cancelling && <CancelTripDialog token={token} trip={cancelling} onClose={() => { setCancelling(null); qc.invalidateQueries({ queryKey: ['trips'] }) }} />}
    </Paper>
  )
}

function CancelTripDialog({ token, trip, onClose }: { token: string; trip: TripSummary; onClose: () => void }) {
  const [reason, setReason] = useState('')
  const cancel = useMutation({ mutationFn: () => api.cancelTrip(token, trip.id, trip.version, reason.trim()), onSuccess: onClose })
  return (
    <Modal opened onClose={onClose} centered radius="lg" title={<Text fw={700}>Cancel the {timeOf(trip.departureAt)} {trip.routeName}?</Text>}>
      <Text size="sm" c="dimmed">Every passenger is told, and can move to another trip free of charge or get a full refund at the counter.</Text>
      <Textarea mt="md" label="Reason" required placeholder="The bus broke down" value={reason} onChange={(e) => setReason(e.currentTarget.value)} autosize minRows={2} />
      {cancel.error && <ApiError error={cancel.error} />}
      <Group justify="flex-end" mt="md">
        <Button variant="default" radius="xl" onClick={onClose}>Keep the trip</Button>
        <Button color="red" radius="xl" disabled={!reason.trim()} loading={cancel.isPending} onClick={() => cancel.mutate()}>Cancel trip</Button>
      </Group>
    </Modal>
  )
}
