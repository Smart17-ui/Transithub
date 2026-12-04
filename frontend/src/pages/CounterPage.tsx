import { useMemo, useState } from 'react'
import {
  Alert, Badge, Button, Checkbox, Chip, Group, Paper, SegmentedControl, Select, SimpleGrid, Stack, Text, TextInput, UnstyledButton,
} from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from 'react-router'
import { MissingSetup, PageHeader } from '../components/PageHeader'
import { IconBus, IconTicket } from '@tabler/icons-react'
import { LIVE } from '../lib/live'
import { api, ApiProblem } from '../api/client'
import type { SalesShift, SeatMap, TripSummary } from '../api/types'
import { ApiError, useMe } from '../components/common'
import { CloseShiftButton, CounterTools } from './CounterTools'
import { freeSeats, kwacha, seatRows, timeOf, zambiaToday } from '../lib/ticketing'

/**
 * The ticket counter (Release 2 §5.5): open a shift at an office, pick a trip, where the
 * passenger boards and gets off, a free seat, then take cash or record the mobile-money
 * transaction ID, and print the ticket.
 */
export { kwacha, timeOf }

export function CounterPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const shift = useQuery({ queryKey: ['shift'], queryFn: () => api.currentShift(token), enabled: can('ticket.sell') })
  if (!can('ticket.sell')) return <Alert color="red" title="Ticket agents only">Only ticket agents sell at the counter.</Alert>
  return (
    <Stack gap="lg">
      <PageHeader icon={IconTicket} section="Ticket office" title="Counter"
        description="Pick a trip, the passenger’s journey and a free seat, take payment and print the ticket." />
      {shift.isPending ? <Text c="dimmed">Loading your shift…</Text>
        : !shift.data ? <OpenShift token={token} />
        : shift.data.status !== 'OPEN' ? <Alert color="orange" title="Shift being checked">You have closed your shift. A supervisor is checking your cash; you can start a new shift after that.</Alert>
        : <>
            <ShiftBar token={token} shift={shift.data} />
            {zambiaDay(shift.data.openedAt) < zambiaToday()
              ? <Alert color="orange" variant="light" title="Yesterday's shift is still open">
                  Close it and count your drawer first, so yesterday's cash isn't mixed with today's. Then start today's shift.
                </Alert>
              : <Sell token={token} />}
            <CounterTools token={token} />
          </>}
    </Stack>
  )
}

const zambiaDay = (iso: string) => zambiaToday(new Date(iso))

/** The shift at a glance, at the top: where, since when, what was sold, what should be in the drawer. */
function ShiftBar({ token, shift }: { token: string; shift: SalesShift }) {
  const today = zambiaDay(shift.openedAt) === zambiaToday()
  const since = today ? timeOf(shift.openedAt)
    : new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', weekday: 'long', hour: '2-digit', minute: '2-digit' }).format(new Date(shift.openedAt))
  return (
    <Paper className={`panel shift-bar${today ? '' : ' shift-bar-stale'}`} p="md">
      <div className="shift-bar-place">
        <Text size="xs" c="dimmed" tt="uppercase" fw={700} lts={0.5}>Your shift</Text>
        <Text fw={800}>{shift.officeName}</Text>
        <Text size="xs" c={today ? 'dimmed' : 'orange'}>since {since}</Text>
      </div>
      <div className="shift-bar-figure"><Text size="xs" c="dimmed">Tickets sold</Text><Text fw={800} size="lg" className="tabular">{shift.ticketsSold}</Text></div>
      <div className="shift-bar-figure"><Text size="xs" c="dimmed">Cash in your drawer</Text><Text fw={800} size="lg" className="tabular">{kwacha(shift.cashIn - shift.cashOut)}</Text></div>
      <div className="shift-bar-figure"><Text size="xs" c="dimmed">Mobile money</Text><Text fw={800} size="lg" className="tabular">{kwacha(shift.mobileMoney)}</Text></div>
      <CloseShiftButton token={token} shift={shift} prominent={!today} />
    </Paper>
  )
}

function OpenShift({ token }: { token: string }) {
  const offices = useQuery({ queryKey: ['network', 'offices'], queryFn: () => api.offices(token) })
  const [office, setOffice] = useState<string | null>(null)
  const qc = useQueryClient()
  const open = useMutation({ mutationFn: () => api.openShift(token, office!), onSuccess: () => qc.invalidateQueries({ queryKey: ['shift'] }) })
  return (
    <Paper className="panel" radius="lg" p="xl" maw={520}>
      <Text fw={700}>Start your shift</Text>
      <Text size="sm" c="dimmed" mb="md">Choose the office you are selling from. Everything you sell and the cash you take is counted for this shift.</Text>
      {offices.data && !offices.data.some((o) => o.active) && <MissingSetup what="Your company has no ticket offices yet. Ask your Operations Manager to add one." to="/network" where="Routes and buses" />}
      <Select label="Ticket office" placeholder="Choose your office" data={(offices.data ?? []).filter((o) => o.active).map((o) => ({ value: o.id, label: `${o.name} (${o.stopName})` }))}
        value={office} onChange={setOffice} />
      <Button mt="md" color="teal" radius="xl" disabled={!office} loading={open.isPending} onClick={() => open.mutate()}>Start shift</Button>
      {open.error && <ApiError error={open.error} />}
    </Paper>
  )
}

function Sell({ token }: { token: string }) {
  const [day, setDay] = useState(zambiaToday())
  const trips = useQuery({ queryKey: ['trips', day], queryFn: () => api.trips(token, day, day), ...LIVE })
  const [trip, setTrip] = useState<TripSummary | null>(null)
  const sellable = (trips.data ?? []).filter((t) => t.status === 'SCHEDULED' && new Date(t.departureAt) > new Date())
  return (
    <SimpleGrid cols={{ base: 1, lg: 3 }} spacing="lg">
      <Paper className="panel" radius="lg" p="lg">
        <Group justify="space-between" mb="sm">
          <Text fw={700}>1. Trip</Text>
          <TextInput type="date" size="xs" value={day} onChange={(e) => { if (e.currentTarget.value) { setDay(e.currentTarget.value); setTrip(null) } }} />
        </Group>
        <Chip.Group value={day} onChange={(v) => { if (typeof v === 'string') { setDay(v); setTrip(null) } }}>
          <Group gap={6} mb="sm">
            {[0, 1, 2].map((n) => {
              const d = zambiaToday(new Date(Date.now() + n * 86_400_000))
              return <Chip key={d} value={d} size="xs" variant="light">{n === 0 ? 'Today' : n === 1 ? 'Tomorrow' : new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric' }).format(new Date(`${d}T12:00:00`))}</Chip>
            })}
          </Group>
        </Chip.Group>
        <Stack gap={6}>
          {sellable.map((t) => (
            <UnstyledButton key={t.id} onClick={() => setTrip(t)} className={`trip-pick${trip?.id === t.id ? ' trip-pick-active' : ''}`}>
              <Group justify="space-between" wrap="nowrap">
                <div><Text fw={700}>{timeOf(t.departureAt)}</Text><Text size="xs" c="dimmed">{t.routeName}</Text></div>
                <div style={{ textAlign: 'right' }}>
                  <Text size="xs" fw={700} c={t.seatCount - t.ticketsSold <= 5 ? 'red' : 'teal'}>{t.seatCount - t.ticketsSold} seats left</Text>
                  <Text size="xs" c="dimmed">{t.busRegistration ?? t.busTypeName}</Text>
                </div>
              </Group>
            </UnstyledButton>
          ))}
          {trips.data && sellable.length === 0 && (
            <Text size="sm" c="dimmed">
              {trips.data.length === 0 ? 'No buses run on this day.'
                : day === zambiaToday() ? "Today's buses have all left or been cancelled. Choose another day with the date above."
                : 'No buses left to sell on this day.'}
            </Text>
          )}
        </Stack>
      </Paper>
      <div style={{ gridColumn: 'span 2' }}>
        {trip ? <SellOnTrip key={trip.id} token={token} trip={trip} /> : <Paper className="panel" radius="lg" p="xl"><div className="empty-state"><IconBus size={36} stroke={1.3} /><Text fw={600}>Choose a trip to start a sale</Text><Text size="sm">Trips still on sale today are on the left. Pick another day with the date.</Text></div></Paper>}
      </div>
    </SimpleGrid>
  )
}

function SellOnTrip({ token, trip }: { token: string; trip: TripSummary }) {
  const routes = useQuery({ queryKey: ['network', 'routes'], queryFn: () => api.routes(token) })
  const stops = routes.data?.find((r) => r.id === trip.routeId)?.stops ?? []
  const [from, setFrom] = useState(0)
  const [to, setTo] = useState<number | null>(null)
  const last = stops.length - 1
  const toPos = to ?? last
  const seats = useQuery({ queryKey: ['seats', trip.id, from, toPos], queryFn: () => api.seatMap(token, trip.id, from, toPos), enabled: stops.length > 1 && toPos > from, ...LIVE })
  const [seat, setSeat] = useState<number | null>(null)
  return (
    <Stack gap="lg">
      <Paper className="panel" radius="lg" p="lg">
        <Text fw={700} mb="sm">2. Journey and seat</Text>
        <Group grow mb="md">
          <Select label="Boards at" data={stops.slice(0, -1).map((s) => ({ value: String(s.position), label: s.stopName }))} value={String(from)}
            onChange={(v) => { const f = Number(v); setFrom(f); if (toPos <= f) setTo(null); setSeat(null) }} allowDeselect={false} />
          <Select label="Gets off at" data={stops.filter((s) => s.position > from).map((s) => ({ value: String(s.position), label: s.stopName }))}
            value={String(toPos)} onChange={(v) => { setTo(Number(v)); setSeat(null) }} allowDeselect={false} />
        </Group>
        {seats.data ? <SeatGrid map={seats.data} selected={seat} onSelect={setSeat} /> : <Text c="dimmed" size="sm">Loading seats…</Text>}
      </Paper>
      {seat && seats.data && <SaleForm token={token} trip={trip} map={seats.data} from={from} to={toPos} seat={seat} onSold={() => setSeat(null)} />}
    </Stack>
  )
}

function SeatGrid({ map, selected, onSelect }: { map: SeatMap; selected: number | null; onSelect: (n: number) => void }) {
  const rows = useMemo(() => seatRows(map.seatRows, map.seatColumns), [map])
  const taken = new Set(map.taken)
  return (
    <div>
      <Group gap="md" mb="xs"><Badge variant="light" color="teal">Free</Badge><Badge variant="filled" color="gray">Taken for this journey</Badge><Text size="xs" c="dimmed">Front of the bus at the top</Text></Group>
      <div className="seat-map">
        {rows.map((row, r) => (
          <div key={r} className="seat-row">
            {row.map((n, i) => n === null ? <span key={i} className="seat-aisle" /> : (
              <button key={i} type="button" disabled={taken.has(n)} aria-pressed={selected === n}
                className={`seat${taken.has(n) ? ' seat-taken' : ''}${selected === n ? ' seat-selected' : ''}`}
                onClick={() => onSelect(n)}>{n}</button>
            ))}
          </div>
        ))}
      </div>
      <Text size="xs" c="dimmed" mt="xs">{freeSeats(map.seatCount, map.taken)} of {map.seatCount} seats free for this journey</Text>
    </div>
  )
}

function SaleForm({ token, trip, map, from, to, seat, onSold }: {
  token: string; trip: TripSummary; map: SeatMap; from: number; to: number; seat: number; onSold: () => void
}) {
  const navigate = useNavigate()
  const qc = useQueryClient()
  const [type, setType] = useState<'ADULT' | 'CHILD'>('ADULT')
  const [form, setForm] = useState({ name: '', phone: '', idNumber: '', reference: '' })
  const [method, setMethod] = useState<'CASH' | 'MTN_MOMO' | 'AIRTEL_MONEY' | 'ZAMTEL_MONEY'>('CASH')
  const [receipt, setReceipt] = useState<string | null>(null)
  // One key per attempt: a retry after a network drop (or a 5xx, which the server does not
  // store) reuses it, so it can never sell twice. Once the server has refused the sale (4xx),
  // that answer is stored under the key, so the next try (another seat, a corrected
  // transaction ID) is a new attempt with a new key.
  const [attempt, setAttempt] = useState(() => crypto.randomUUID())
  const price = type === 'ADULT' ? map.adultFare : map.childFare
  const sell = useMutation({
    mutationFn: () => {
      const sale = {
        tripId: trip.id, fromPosition: from, toPosition: to, seatNumber: seat, passengerName: form.name.trim(),
        passengerPhone: form.phone.trim() || null, passengerIdNumber: form.idNumber.trim() || null, passengerType: type,
        paymentMethod: method, paymentReference: method === 'CASH' ? null : form.reference.trim(),
      }
      // R-44: a sale written on a numbered manual receipt while the office was offline.
      return receipt !== null ? api.backCapture(token, sale, receipt.trim(), attempt) : api.sell(token, sale, attempt)
    },
    onSuccess: (ticket) => {
      qc.invalidateQueries({ queryKey: ['seats'] }); qc.invalidateQueries({ queryKey: ['shift'] })
      onSold()
      navigate(`/tickets/${ticket.id}?print=1`)
    },
    onError: (error) => {
      if (error instanceof ApiProblem && error.status < 500) setAttempt(crypto.randomUUID())
      qc.invalidateQueries({ queryKey: ['seats'] })
    },
  })
  const ok = (receipt === null || receipt.trim()) && form.name.trim() && (type === 'CHILD' || form.phone.trim()) && (method === 'CASH' || form.reference.trim())
    && (!map.requiresPassengerId || type === 'CHILD' || form.idNumber.trim()) && price != null
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group justify="space-between" mb="sm">
        <Text fw={700}>3. Passenger and payment · seat {seat}</Text>
        <Text fw={800} size="xl">{price != null ? kwacha(price) : 'No fare set'}</Text>
      </Group>
      <SegmentedControl mb="sm" value={type} onChange={(v) => setType(v as 'ADULT' | 'CHILD')}
        data={[{ value: 'ADULT', label: 'Adult' }, { value: 'CHILD', label: 'Child with an adult' }]} />
      <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="sm">
        <TextInput label="Full name" required value={form.name} onChange={(e) => setForm({ ...form, name: e.currentTarget.value })} />
        <TextInput label="Phone" required={type === 'ADULT'} placeholder="+260 97…" value={form.phone} onChange={(e) => setForm({ ...form, phone: e.currentTarget.value })}
          description="For the SMS ticket and trip updates" />
        {map.requiresPassengerId && type === 'ADULT' && <TextInput label="NRC or passport number" required value={form.idNumber} onChange={(e) => setForm({ ...form, idNumber: e.currentTarget.value })} />}
      </SimpleGrid>
      <SegmentedControl mt="md" fullWidth value={method} onChange={(v) => setMethod(v as typeof method)}
        data={[{ value: 'CASH', label: 'Cash' }, { value: 'MTN_MOMO', label: 'MTN MoMo' }, { value: 'AIRTEL_MONEY', label: 'Airtel Money' }, { value: 'ZAMTEL_MONEY', label: 'Zamtel Money' }]} />
      {method !== 'CASH' && (
        <TextInput mt="sm" label="Transaction ID" required placeholder="From the payment message on the passenger's phone"
          value={form.reference} onChange={(e) => setForm({ ...form, reference: e.currentTarget.value })}
          description={`Check that ${price != null ? kwacha(price) : 'the fare'} reached your company's ${method === 'MTN_MOMO' ? 'MoMo' : method === 'AIRTEL_MONEY' ? 'Airtel Money' : 'Zamtel Money'} account first.`} />
      )}
      <Checkbox mt="md" label="This was sold on a manual receipt while TransitHub was offline" checked={receipt !== null}
        onChange={(e) => setReceipt(e.currentTarget.checked ? '' : null)} />
      {receipt !== null && <TextInput mt="xs" label="Manual receipt number" required value={receipt} onChange={(e) => setReceipt(e.currentTarget.value)} />}
      {sell.error && <ApiError error={sell.error} />}
      <Button mt="md" fullWidth size="md" color="teal" radius="xl" disabled={!ok} loading={sell.isPending} onClick={() => sell.mutate()}>
        Sell and print ticket
      </Button>
    </Paper>
  )
}
