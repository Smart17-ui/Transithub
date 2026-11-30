import { useEffect, useMemo, useState } from 'react'
import { ActionIcon, Alert, Button, Group, NumberInput, Paper, Select, Stack, Table, Text, TextInput } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { MissingSetup, PageHeader } from '../components/PageHeader'
import { IconCoin } from '@tabler/icons-react'
import { api } from '../api/client'
import { ApiError, useMe } from '../components/common'
import { stopPairs } from '../lib/ticketing'

/**
 * Fares and the refund policy (Release 2 §5.3): a price for each pair of stops, adult
 * and child, from a date; and how much comes back when a passenger cancels.
 */
const zambiaToday = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Africa/Lusaka' }).format(new Date())

export function FaresPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const manage = can('fare.manage')
  return (
    <Stack gap="lg">
      <PageHeader icon={IconCoin} section="Operations" title="Fares and refunds"
        description="What each journey costs, and how much a passenger gets back if they cancel. Tickets already sold keep the price paid." />
      <FareTable token={token} manage={manage} />
      <RefundPolicy token={token} manage={manage} />
    </Stack>
  )
}

function FareTable({ token, manage }: { token: string; manage: boolean }) {
  const routes = useQuery({ queryKey: ['network', 'routes'], queryFn: () => api.routes(token) })
  const [routeId, setRouteId] = useState<string | null>(null)
  const route = routes.data?.find((r) => r.id === routeId)
  const fares = useQuery({ queryKey: ['fares', routeId], queryFn: () => api.fares(token, routeId!), enabled: !!routeId })
  const qc = useQueryClient()
  const [validFrom, setValidFrom] = useState(zambiaToday())
  const [prices, setPrices] = useState<Record<string, { adult: number | ''; child: number | '' }>>({})

  const pairs = useMemo(() => {
    return route ? stopPairs(route.stops.map((s) => s.stopName)) : []
  }, [route])

  const today = zambiaToday()
  const current = (from: number, to: number, type: string) =>
    fares.data?.filter((f) => f.fromPosition === from && f.toPosition === to && f.passengerType === type && f.validFrom <= today).at(-1)
  const upcoming = (from: number, to: number, type: string) =>
    fares.data?.find((f) => f.fromPosition === from && f.toPosition === to && f.passengerType === type && f.validFrom > today)

  useEffect(() => { setPrices({}) }, [routeId])

  const save = useMutation({
    mutationFn: () => api.setFares(token, {
      routeId: routeId!, validFrom,
      prices: pairs.filter((p) => prices[`${p.from}-${p.to}`]?.adult)
        .map((p) => {
          const v = prices[`${p.from}-${p.to}`]
          return { fromPosition: p.from, toPosition: p.to, adult: Number(v.adult), child: v.child === '' ? null : Number(v.child) }
        }),
    }),
    onSuccess: () => { setPrices({}); qc.invalidateQueries({ queryKey: ['fares', routeId] }) },
  })
  const entered = Object.values(prices).filter((v) => v.adult).length

  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group align="flex-end" mb="md" wrap="wrap">
        <Select label="Route" w={280} placeholder={routes.data?.some((r) => r.active) ? 'Choose a route' : 'No routes yet'} data={(routes.data ?? []).filter((r) => r.active).map((r) => ({ value: r.id, label: r.name }))}
          value={routeId} onChange={setRouteId} />
        {manage && routeId && <TextInput label="New prices start on" type="date" value={validFrom} min={today} onChange={(e) => setValidFrom(e.currentTarget.value)} />}
      </Group>
      {routes.data && !routes.data.some((r) => r.active) && <MissingSetup what="You have no routes yet, so there are no journeys to price." to="/network" where="Routes and buses" />}
      {!routeId ? <Text c="dimmed" size="sm">Choose a route to see and set its fares.</Text> : (
        <>
          <Table.ScrollContainer minWidth={640}>
            <Table verticalSpacing={6}>
              <Table.Thead><Table.Tr><Table.Th>Journey</Table.Th><Table.Th>Adult now</Table.Th><Table.Th>Child now</Table.Th>
                {manage && <><Table.Th>New adult (K)</Table.Th><Table.Th>New child (K)</Table.Th></>}</Table.Tr></Table.Thead>
              <Table.Tbody>
                {pairs.map((p) => {
                  const key = `${p.from}-${p.to}`
                  const a = current(p.from, p.to, 'ADULT'); const c = current(p.from, p.to, 'CHILD')
                  const ua = upcoming(p.from, p.to, 'ADULT')
                  return (
                    <Table.Tr key={key}>
                      <Table.Td fw={600}>{p.label}</Table.Td>
                      <Table.Td>{a ? `K${a.amount.toFixed(2)}` : <Text span c="dimmed" size="sm">not set</Text>}
                        {ua && <Text size="xs" c="dimmed">K{ua.amount.toFixed(2)} from {ua.validFrom}</Text>}</Table.Td>
                      <Table.Td>{c ? `K${c.amount.toFixed(2)}` : <Text span c="dimmed" size="sm">—</Text>}</Table.Td>
                      {manage && <>
                        <Table.Td><NumberInput size="xs" w={110} min={0} decimalScale={2} prefix="K" value={prices[key]?.adult ?? ''}
                          onChange={(v) => setPrices({ ...prices, [key]: { adult: v === '' ? '' : Number(v), child: prices[key]?.child ?? '' } })} /></Table.Td>
                        <Table.Td><NumberInput size="xs" w={110} min={0} decimalScale={2} prefix="K" value={prices[key]?.child ?? ''}
                          onChange={(v) => setPrices({ ...prices, [key]: { adult: prices[key]?.adult ?? '', child: v === '' ? '' : Number(v) } })} /></Table.Td>
                      </>}
                    </Table.Tr>
                  )
                })}
              </Table.Tbody>
            </Table>
          </Table.ScrollContainer>
          {manage && (
            <Group justify="space-between" mt="md">
              <Text size="sm" c="dimmed">{entered ? `${entered} new price${entered > 1 ? 's' : ''} from ${validFrom}` : 'Enter the new adult price for each journey you want to change.'}</Text>
              <Button color="teal" radius="xl" disabled={!entered} loading={save.isPending} onClick={() => save.mutate()}>Save prices</Button>
            </Group>
          )}
          {save.error && <ApiError error={save.error} />}
        </>
      )}
    </Paper>
  )
}

function RefundPolicy({ token, manage }: { token: string; manage: boolean }) {
  const policy = useQuery({ queryKey: ['refund-policy'], queryFn: () => api.refundPolicy(token) })
  const qc = useQueryClient()
  const [bands, setBands] = useState<{ hoursBefore: number; percent: number }[] | null>(null)
  const shown = bands ?? policy.data?.bands ?? []
  const save = useMutation({
    mutationFn: () => api.setRefundPolicy(token, { version: policy.data?.version ?? -1, bands: shown }),
    onSuccess: () => { setBands(null); qc.invalidateQueries({ queryKey: ['refund-policy'] }) },
  })
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Text fw={700}>Refund policy</Text>
      <Text size="sm" c="dimmed" mb="sm">When a passenger cancels, they get back the share of the price for the earliest rule they meet. Later than every rule: nothing back. If you cancel a trip yourselves, passengers always get everything back.</Text>
      {shown.length === 0 && <Alert color="gray" variant="light" mb="sm">No refunds are set: cancelled tickets get nothing back.</Alert>}
      <Stack gap="xs">
        {shown.map((b, i) => (
          <Group key={i} gap="xs">
            <Text size="sm">Cancelled at least</Text>
            <NumberInput size="xs" w={80} min={0} max={720} value={b.hoursBefore} disabled={!manage}
              onChange={(v) => setBands(shown.map((x, j) => j === i ? { ...x, hoursBefore: Number(v) || 0 } : x))} />
            <Text size="sm">hours before departure:</Text>
            <NumberInput size="xs" w={80} min={0} max={100} suffix="%" value={b.percent} disabled={!manage}
              onChange={(v) => setBands(shown.map((x, j) => j === i ? { ...x, percent: Number(v) || 0 } : x))} />
            <Text size="sm">back</Text>
            {manage && <ActionIcon variant="subtle" color="red" aria-label="Remove rule" onClick={() => setBands(shown.filter((_, j) => j !== i))}>✕</ActionIcon>}
          </Group>
        ))}
      </Stack>
      {manage && (
        <Group mt="sm">
          <Button size="xs" variant="default" radius="xl" onClick={() => setBands([...shown, { hoursBefore: 24, percent: 100 }])}>Add a rule</Button>
          <Button size="xs" color="teal" radius="xl" disabled={!bands} loading={save.isPending} onClick={() => save.mutate()}>Save policy</Button>
        </Group>
      )}
      {save.error && <ApiError error={save.error} />}
    </Paper>
  )
}
