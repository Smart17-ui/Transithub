import { useState } from 'react'
import {
  ActionIcon, Alert, Badge, Button, Group, NumberInput, Paper, Select, SimpleGrid, Stack, Switch, Table, Tabs, Text, TextInput,
} from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { PageHeader } from '../components/PageHeader'
import { IconRoute } from '@tabler/icons-react'
import { api } from '../api/client'
import type { NetworkStop } from '../api/types'
import { ApiError, useMe } from '../components/common'

/**
 * A bus company's network and fleet (Release 2 §5.2): stops, routes, buses and ticket
 * offices. Operations Managers and Company Administrators make changes; other staff can look.
 */
export function NetworkPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const manage = can('network.manage')
  return (
    <Stack gap="lg">
      <PageHeader icon={IconRoute} section="Operations" title="Routes and buses"
        description="Your stops, the routes your buses run, your fleet and your ticket offices. Fares and the timetable build on these." />
      <Tabs defaultValue="stops" radius="md" keepMounted={false}>
        <Tabs.List mb="md">
          <Tabs.Tab value="stops">Stops</Tabs.Tab>
          <Tabs.Tab value="routes">Routes</Tabs.Tab>
          <Tabs.Tab value="buses">Buses</Tabs.Tab>
          <Tabs.Tab value="offices">Ticket offices</Tabs.Tab>
        </Tabs.List>
        <Tabs.Panel value="stops"><Stops token={token} manage={manage} /></Tabs.Panel>
        <Tabs.Panel value="routes"><Routes token={token} manage={manage} /></Tabs.Panel>
        <Tabs.Panel value="buses"><Buses token={token} manage={manage} /></Tabs.Panel>
        <Tabs.Panel value="offices"><Offices token={token} manage={manage} /></Tabs.Panel>
      </Tabs>
    </Stack>
  )
}

function useStops(token: string) {
  return useQuery({ queryKey: ['network', 'stops'], queryFn: () => api.stops(token) })
}

const stopOptions = (stops: NetworkStop[] | undefined) =>
  (stops ?? []).filter((s) => s.active).map((s) => ({ value: s.id, label: `${s.name} (${s.town})` }))

function Stops({ token, manage }: { token: string; manage: boolean }) {
  const stops = useStops(token)
  const qc = useQueryClient()
  const [form, setForm] = useState({ name: '', town: '' })
  const create = useMutation({
    mutationFn: () => api.createStop(token, form),
    onSuccess: () => { setForm({ name: '', town: '' }); qc.invalidateQueries({ queryKey: ['network'] }) },
  })
  const toggle = useMutation({
    mutationFn: (s: NetworkStop) => api.updateStop(token, s.id, { version: s.version, name: s.name, town: s.town, active: !s.active }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['network'] }),
  })
  return (
    <Paper className="panel" radius="lg" p="lg">
      {manage && (
        <Group align="flex-end" mb="md" wrap="wrap">
          <TextInput label="Stop name" placeholder="Lusaka Intercity" value={form.name} onChange={(e) => setForm({ ...form, name: e.currentTarget.value })} />
          <TextInput label="Town" placeholder="Lusaka" value={form.town} onChange={(e) => setForm({ ...form, town: e.currentTarget.value })} />
          <Button color="teal" radius="xl" disabled={!form.name.trim() || !form.town.trim()} loading={create.isPending} onClick={() => create.mutate()}>Add stop</Button>
        </Group>
      )}
      {(create.error ?? toggle.error) && <ApiError error={(create.error ?? toggle.error)!} />}
      <Table verticalSpacing="xs">
        <Table.Thead><Table.Tr><Table.Th>Stop</Table.Th><Table.Th>Town</Table.Th><Table.Th>Status</Table.Th><Table.Th /></Table.Tr></Table.Thead>
        <Table.Tbody>
          {(stops.data ?? []).map((s) => (
            <Table.Tr key={s.id}>
              <Table.Td fw={600}>{s.name}</Table.Td><Table.Td>{s.town}</Table.Td>
              <Table.Td><Badge variant="light" color={s.active ? 'green' : 'gray'}>{s.active ? 'In use' : 'Retired'}</Badge></Table.Td>
              <Table.Td ta="right">{manage && <Button size="xs" variant="subtle" onClick={() => toggle.mutate(s)}>{s.active ? 'Retire' : 'Bring back'}</Button>}</Table.Td>
            </Table.Tr>
          ))}
        </Table.Tbody>
      </Table>
      {stops.data?.length === 0 && <Text c="dimmed" size="sm">No stops yet. Add the bus stations and towns your buses stop at.</Text>}
    </Paper>
  )
}

function Routes({ token, manage }: { token: string; manage: boolean }) {
  const stops = useStops(token)
  const routes = useQuery({ queryKey: ['network', 'routes'], queryFn: () => api.routes(token) })
  const qc = useQueryClient()
  const [name, setName] = useState('')
  const [legs, setLegs] = useState<{ stopId: string | null; minutes: number }[]>([{ stopId: null, minutes: 0 }, { stopId: null, minutes: 60 }])
  const create = useMutation({
    mutationFn: () => api.createRoute(token, { name, stops: legs.map((l) => ({ stopId: l.stopId!, minutesFromStart: l.minutes })) }),
    onSuccess: () => { setName(''); setLegs([{ stopId: null, minutes: 0 }, { stopId: null, minutes: 60 }]); qc.invalidateQueries({ queryKey: ['network'] }) },
  })
  const toggle = useMutation({
    mutationFn: (r: { id: string; version: number; active: boolean }) => api.setRouteActive(token, r.id, { version: r.version, active: !r.active }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['network'] }),
  })
  const passengerId = useMutation({
    mutationFn: ({ route, required }: { route: { id: string; version: number }; required: boolean }) =>
      api.setPassengerIdRequired(token, route.id, route.version, required),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['network'] }),
  })
  const options = stopOptions(stops.data)
  const ready = name.trim() && legs.every((l) => l.stopId)
  return (
    <Stack>
      {manage && (
        <Paper className="panel" radius="lg" p="lg">
          <Text fw={700} mb="xs">New route</Text>
          {stops.data && stops.data.filter((x) => x.active).length < 2 && <Alert color="amber" variant="light" mb="sm">Add at least two stops first, on the <b>Stops</b> tab.</Alert>}
          <Text size="sm" c="dimmed" mb="sm">List the stops in order, with how many minutes after departure the bus reaches each one. A route’s stops can’t change later; retire it and make a new one instead.</Text>
          <TextInput label="Route name" placeholder="Lusaka–Livingstone" value={name} onChange={(e) => setName(e.currentTarget.value)} maw={360} mb="sm" />
          <Stack gap="xs">
            {legs.map((leg, i) => (
              <Group key={i} align="flex-end" wrap="nowrap">
                <Select label={i === 0 ? 'Departs from' : `Stop ${i + 1}`} data={options} value={leg.stopId} searchable w={280}
                  onChange={(v) => setLegs(legs.map((l, j) => j === i ? { ...l, stopId: v } : l))} />
                <NumberInput label="Minutes after departure" min={0} value={leg.minutes} disabled={i === 0} w={200}
                  onChange={(v) => setLegs(legs.map((l, j) => j === i ? { ...l, minutes: Number(v) || 0 } : l))} />
                {i > 1 && <ActionIcon variant="subtle" color="red" aria-label="Remove stop" mb={4} onClick={() => setLegs(legs.filter((_, j) => j !== i))}>✕</ActionIcon>}
              </Group>
            ))}
          </Stack>
          <Group mt="sm">
            <Button variant="default" radius="xl" size="xs" onClick={() => setLegs([...legs, { stopId: null, minutes: (legs.at(-1)?.minutes ?? 0) + 60 }])}>Add another stop</Button>
            <Button color="teal" radius="xl" disabled={!ready} loading={create.isPending} onClick={() => create.mutate()}>Create route</Button>
          </Group>
          {create.error && <ApiError error={create.error} />}
        </Paper>
      )}
      {(toggle.error ?? passengerId.error) && <ApiError error={(toggle.error ?? passengerId.error)!} />}
      {(routes.data ?? []).map((r) => (
        <Paper key={r.id} className="panel" radius="lg" p="lg">
          <Group justify="space-between">
            <Group gap="sm"><Text fw={700}>{r.name}</Text><Badge variant="light" color={r.active ? 'green' : 'gray'}>{r.active ? 'Running' : 'Retired'}</Badge></Group>
            <Group gap="xs">
              {manage ? (
                <Switch size="xs" label="Passengers give NRC or passport" checked={r.requiresPassengerId}
                  onChange={(e) => passengerId.mutate({ route: r, required: e.currentTarget.checked })} />
              ) : r.requiresPassengerId && <Badge variant="outline" size="sm">NRC or passport needed</Badge>}
              {manage && <Button size="xs" variant="subtle" onClick={() => toggle.mutate(r)}>{r.active ? 'Retire' : 'Bring back'}</Button>}
            </Group>
          </Group>
          <Text size="sm" c="dimmed" mt={6}>
            {r.stops.map((s) => `${s.stopName}${s.minutesFromStart ? ` (+${Math.floor(s.minutesFromStart / 60)}h${String(s.minutesFromStart % 60).padStart(2, '0')})` : ''}`).join('  →  ')}
          </Text>
        </Paper>
      ))}
      {routes.data?.length === 0 && <Text c="dimmed" size="sm">No routes yet.</Text>}
    </Stack>
  )
}

function Buses({ token, manage }: { token: string; manage: boolean }) {
  const types = useQuery({ queryKey: ['network', 'bus-types'], queryFn: () => api.busTypes(token) })
  const buses = useQuery({ queryKey: ['network', 'buses'], queryFn: () => api.buses(token) })
  const qc = useQueryClient()
  const [type, setType] = useState({ name: '', seatRows: 15, seatColumns: 'AB-CD' })
  const [bus, setBus] = useState<{ registrationNumber: string; busTypeId: string | null }>({ registrationNumber: '', busTypeId: null })
  const createType = useMutation({
    mutationFn: () => api.createBusType(token, type),
    onSuccess: () => { setType({ name: '', seatRows: 15, seatColumns: 'AB-CD' }); qc.invalidateQueries({ queryKey: ['network'] }) },
  })
  const createBus = useMutation({
    mutationFn: () => api.createBus(token, { registrationNumber: bus.registrationNumber, busTypeId: bus.busTypeId! }),
    onSuccess: () => { setBus({ registrationNumber: '', busTypeId: null }); qc.invalidateQueries({ queryKey: ['network'] }) },
  })
  const toggle = useMutation({
    mutationFn: (b: { id: string; version: number; busTypeId: string; active: boolean }) =>
      api.updateBus(token, b.id, { version: b.version, busTypeId: b.busTypeId, active: !b.active }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['network'] }),
  })
  const perRow = type.seatColumns.replace(/-/g, '').length
  return (
    <SimpleGrid cols={{ base: 1, md: 2 }} spacing="lg">
      <Paper className="panel" radius="lg" p="lg">
        <Text fw={700}>Bus types</Text>
        <Text size="sm" c="dimmed" mb="sm">The seat layout. Seats are numbered row by row from the front.</Text>
        {manage && (
          <Stack gap="xs" mb="md">
            <TextInput label="Name" placeholder="Big bus 2+2" value={type.name} onChange={(e) => setType({ ...type, name: e.currentTarget.value })} />
            <Group grow>
              <NumberInput label="Rows" min={1} max={30} value={type.seatRows} onChange={(v) => setType({ ...type, seatRows: Number(v) || 1 })} />
              <TextInput label="One row" description="Letters are seats, - is the aisle" value={type.seatColumns}
                onChange={(e) => setType({ ...type, seatColumns: e.currentTarget.value.toUpperCase() })} />
            </Group>
            <Group justify="space-between">
              <Text size="sm" c="dimmed">{perRow * type.seatRows} seats</Text>
              <Button color="teal" radius="xl" size="xs" disabled={!type.name.trim()} loading={createType.isPending} onClick={() => createType.mutate()}>Add bus type</Button>
            </Group>
            {createType.error && <ApiError error={createType.error} />}
          </Stack>
        )}
        {(types.data ?? []).map((t) => (
          <Group key={t.id} justify="space-between" className="list-row" py={6}>
            <Text size="sm" fw={600}>{t.name}</Text>
            <Text size="sm" c="dimmed">{t.seatRows} rows · {t.seatColumns.replace(/-/g, ' | ')} · {t.seatCount} seats</Text>
          </Group>
        ))}
      </Paper>
      <Paper className="panel" radius="lg" p="lg">
        <Text fw={700}>Fleet</Text>
        <Text size="sm" c="dimmed" mb="sm">Each bus and its layout.</Text>
        {manage && (
          <Stack gap="xs" mb="md">
            <Group grow align="flex-end">
              <TextInput label="Registration number" placeholder="ABC 1234" value={bus.registrationNumber}
                onChange={(e) => setBus({ ...bus, registrationNumber: e.currentTarget.value })} />
              <Select label="Bus type" placeholder={types.data?.some((t) => t.active) ? 'Choose' : 'Add a bus type first'} data={(types.data ?? []).filter((t) => t.active).map((t) => ({ value: t.id, label: `${t.name} (${t.seatCount})` }))}
                value={bus.busTypeId} onChange={(v) => setBus({ ...bus, busTypeId: v })} />
            </Group>
            <Group justify="flex-end">
              <Button color="teal" radius="xl" size="xs" disabled={!bus.registrationNumber.trim() || !bus.busTypeId} loading={createBus.isPending} onClick={() => createBus.mutate()}>Add bus</Button>
            </Group>
            {(createBus.error ?? toggle.error) && <ApiError error={(createBus.error ?? toggle.error)!} />}
          </Stack>
        )}
        {(buses.data ?? []).map((b) => (
          <Group key={b.id} justify="space-between" className="list-row" py={6}>
            <div><Text size="sm" fw={600}>{b.registrationNumber}</Text><Text size="xs" c="dimmed">{b.busTypeName} · {b.seatCount} seats</Text></div>
            <Group gap="xs">
              <Badge variant="light" color={b.active ? 'green' : 'gray'}>{b.active ? 'On the road' : 'Off the road'}</Badge>
              {manage && <Button size="xs" variant="subtle" onClick={() => toggle.mutate(b)}>{b.active ? 'Take off the road' : 'Put back'}</Button>}
            </Group>
          </Group>
        ))}
        {buses.data?.length === 0 && <Text c="dimmed" size="sm">No buses yet.</Text>}
      </Paper>
    </SimpleGrid>
  )
}

function Offices({ token, manage }: { token: string; manage: boolean }) {
  const stops = useStops(token)
  const offices = useQuery({ queryKey: ['network', 'offices'], queryFn: () => api.offices(token) })
  const qc = useQueryClient()
  const [form, setForm] = useState<{ name: string; stopId: string | null }>({ name: '', stopId: null })
  const create = useMutation({
    mutationFn: () => api.createOffice(token, { name: form.name, stopId: form.stopId! }),
    onSuccess: () => { setForm({ name: '', stopId: null }); qc.invalidateQueries({ queryKey: ['network'] }) },
  })
  const toggle = useMutation({
    mutationFn: (o: { id: string; version: number; name: string; stopId: string; active: boolean }) =>
      api.updateOffice(token, o.id, { version: o.version, name: o.name, stopId: o.stopId, active: !o.active }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['network'] }),
  })
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Text size="sm" c="dimmed" mb="sm">Where your agents sell tickets. Agents choose their office when they start a shift, so cash is checked per office.</Text>
      {manage && (
        <Group align="flex-end" mb="md" wrap="wrap">
          <TextInput label="Office name" placeholder="Intercity" value={form.name} onChange={(e) => setForm({ ...form, name: e.currentTarget.value })} />
          <Select label="At stop" placeholder={stops.data?.some((x) => x.active) ? 'Choose a stop' : 'Add stops first'} data={stopOptions(stops.data)} value={form.stopId} onChange={(v) => setForm({ ...form, stopId: v })} searchable />
          <Button color="teal" radius="xl" disabled={!form.name.trim() || !form.stopId} loading={create.isPending} onClick={() => create.mutate()}>Add office</Button>
        </Group>
      )}
      {(create.error ?? toggle.error) && <ApiError error={(create.error ?? toggle.error)!} />}
      {(offices.data ?? []).map((o) => (
        <Group key={o.id} justify="space-between" className="list-row" py={6}>
          <div><Text size="sm" fw={600}>{o.name}</Text><Text size="xs" c="dimmed">{o.stopName}</Text></div>
          <Group gap="xs">
            <Badge variant="light" color={o.active ? 'green' : 'gray'}>{o.active ? 'Open' : 'Closed'}</Badge>
            {manage && <Button size="xs" variant="subtle" onClick={() => toggle.mutate(o)}>{o.active ? 'Close office' : 'Reopen'}</Button>}
          </Group>
        </Group>
      ))}
      {offices.data?.length === 0 && <Alert color="gray" variant="light">No ticket offices yet.</Alert>}
    </Paper>
  )
}
