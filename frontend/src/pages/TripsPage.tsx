import { useState } from 'react'
import {
  ActionIcon, Alert, Badge, Button, Chip, Group, Menu, Modal, SegmentedControl, Select, SimpleGrid, Stack, Tabs, Text, TextInput, Textarea,
} from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useSearchParams } from 'react-router'
import {
  IconBan, IconCalendarPlus, IconCalendarTime, IconChevronLeft, IconChevronRight, IconDots, IconPlus, IconRoute,
} from '@tabler/icons-react'
import { MissingSetup, PageHeader } from '../components/PageHeader'
import { LIVE } from '../lib/live'
import { api } from '../api/client'
import type { Timetable, TripSummary } from '../api/types'
import { ApiError, useMe } from '../components/common'
import { CrewAvatar } from '../components/CrewAvatar'
import { Kpi, KpiStrip, Panel, Pill, type Tone } from '../components/Panels'
import { timeOf, zambiaToday } from '../lib/ticketing'

/**
 * Timetable and trips (Release 2 §5.4, Release 4): one day's trips at a time, with their bus
 * and crew (a trip can't leave without a bus and a driver, R4-2), and the timetable that
 * creates each day's trips 30 days ahead. Extra trips and new timetable lines are added in
 * dialogs, so the page shows the work, not the forms.
 */
const DAYS = ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY']
const short = (d: string) => d.charAt(0) + d.slice(1, 3).toLowerCase()
const addDays = (iso: string, n: number) => {
  const d = new Date(iso + 'T12:00:00Z')
  d.setUTCDate(d.getUTCDate() + n)
  return d.toISOString().slice(0, 10)
}
const dayName = (iso: string, opts: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat('en-GB', { timeZone: 'UTC', ...opts }).format(new Date(iso + 'T12:00:00Z'))

function tripState(t: TripSummary): { tone: Tone; text: string; note?: string } {
  if (t.status === 'CANCELLED') return { tone: 'muted', text: 'Cancelled', note: t.cancelReason ?? undefined }
  if (t.status === 'DEPARTED') return { tone: 'info', text: 'On the road', note: t.departureRecordedBySystem ? 'Departure not recorded by the conductor' : undefined }
  if (t.status === 'COMPLETED') return { tone: 'muted', text: 'Completed' }
  if (new Date(t.departureAt) <= new Date()) return { tone: 'warn', text: 'Time passed', note: 'Not marked departed yet; TransitHub does it 2 hours after departure.' }
  if (t.notReady.length > 0) return { tone: 'bad', text: 'Can’t leave yet', note: t.notReady.join(', ') }
  if (!t.conductorId) return { tone: 'info', text: 'Ready', note: 'No conductor yet' }
  return { tone: 'ok', text: 'Ready' }
}

export function TripsPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const manage = can('trip.manage')
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') === 'timetable' ? 'timetable' : 'trips'
  const [day, setDay] = useState(zambiaToday())
  const [dialog, setDialog] = useState<'extra' | 'timetable' | null>(null)
  const timetables = useQuery({ queryKey: ['timetables'], queryFn: () => api.timetables(token) })
  const activeLines = (timetables.data ?? []).filter((t) => t.active).length

  return (
    <Stack gap={20}>
      <PageHeader icon={IconCalendarTime} section="Operations" title="Timetable and trips"
        description="Each day’s departures with their bus and crew. Your timetable creates the trips 30 days ahead."
        actions={manage && (
          <Group gap="xs">
            <Button variant="default" leftSection={<IconPlus size={16} />} onClick={() => setDialog('extra')}>Extra trip</Button>
            <Button color="navy" leftSection={<IconCalendarPlus size={16} />} onClick={() => setDialog('timetable')}>Add to timetable</Button>
          </Group>
        )} />

      <Tabs value={tab} onChange={(v) => setParams(v === 'timetable' ? { tab: 'timetable' } : {}, { replace: true })} keepMounted={false}>
        <Tabs.List mb="lg">
          <Tabs.Tab value="trips" leftSection={<IconRoute size={16} />}>Trips by day</Tabs.Tab>
          <Tabs.Tab value="timetable" leftSection={<IconCalendarTime size={16} />}
            rightSection={timetables.data && <Badge size="sm" variant="light" color="gray">{activeLines}</Badge>}>Timetable</Tabs.Tab>
        </Tabs.List>
        <Tabs.Panel value="trips"><DayTrips token={token} manage={manage} day={day} setDay={setDay} /></Tabs.Panel>
        <Tabs.Panel value="timetable"><TimetableList token={token} manage={manage} timetables={timetables.data} error={timetables.error}
          onAdd={() => setDialog('timetable')} /></Tabs.Panel>
      </Tabs>

      {dialog === 'timetable' && <TimetableDialog token={token} onClose={() => setDialog(null)} />}
      {dialog === 'extra' && <ExtraTripDialog token={token} day={day} onClose={(on) => { setDialog(null); if (on) setDay(on) }} />}
    </Stack>
  )
}

// --- one day's trips -----------------------------------------------------------------

function DayBar({ day, setDay }: { day: string; setDay: (d: string) => void }) {
  const today = zambiaToday()
  const [start, setStart] = useState(day < today ? day : today)
  const days = Array.from({ length: 7 }, (_, i) => addDays(start, i))
  const go = (d: string) => { setDay(d); if (d < start || d > addDays(start, 6)) setStart(d) }
  return (
    <Group gap={6} wrap="wrap" className="daybar">
      <ActionIcon variant="default" size={44} aria-label="Earlier days" onClick={() => setStart(addDays(start, -7))}><IconChevronLeft size={18} /></ActionIcon>
      {days.map((d) => (
        <button key={d} type="button" className="daybar-day" aria-pressed={d === day} onClick={() => setDay(d)}>
          <small>{d === today ? 'Today' : dayName(d, { weekday: 'short' })}</small>
          <b>{dayName(d, { day: 'numeric', month: 'short' })}</b>
        </button>
      ))}
      <ActionIcon variant="default" size={44} aria-label="Later days" onClick={() => setStart(addDays(start, 7))}><IconChevronRight size={18} /></ActionIcon>
      <TextInput type="date" value={day} aria-label="Go to a day" onChange={(e) => e.currentTarget.value && go(e.currentTarget.value)} />
    </Group>
  )
}

function DayTrips({ token, manage, day, setDay }: { token: string; manage: boolean; day: string; setDay: (d: string) => void }) {
  const qc = useQueryClient()
  const trips = useQuery({ queryKey: ['trips', day], queryFn: () => api.trips(token, day, day), ...LIVE })
  const buses = useQuery({ queryKey: ['network', 'buses'], queryFn: () => api.buses(token), enabled: manage })
  const drivers = useQuery({ queryKey: ['drivers'], queryFn: () => api.drivers(token), enabled: manage })
  const conductors = useQuery({ queryKey: ['conductors'], queryFn: () => api.conductors(token), enabled: manage })
  const [route, setRoute] = useState<string | null>(null)
  const [show, setShow] = useState<'all' | 'attention'>('all')
  const [cancelling, setCancelling] = useState<TripSummary | null>(null)
  const changed = () => { qc.invalidateQueries({ queryKey: ['trips'] }); qc.invalidateQueries({ queryKey: ['overview'] }) }
  const assignBus = useMutation({
    mutationFn: ({ trip, busId }: { trip: TripSummary; busId: string }) => api.assignBus(token, trip.id, trip.version, busId), onSuccess: changed,
  })
  const assignDriver = useMutation({
    mutationFn: ({ trip, driverId }: { trip: TripSummary; driverId: string }) => api.assignDriver(token, trip.id, trip.version, driverId),
    onSuccess: () => { changed(); qc.invalidateQueries({ queryKey: ['drivers'] }) },
  })
  const assignConductor = useMutation({
    mutationFn: ({ trip, conductorId }: { trip: TripSummary; conductorId: string }) => api.assignConductor(token, trip.id, trip.version, conductorId),
    onSuccess: () => { changed(); qc.invalidateQueries({ queryKey: ['conductors'] }) },
  })
  const error = assignBus.error ?? assignDriver.error ?? assignConductor.error

  const all = trips.data ?? []
  const running = all.filter((t) => t.status !== 'CANCELLED')
  const scheduled = running.filter((t) => t.status === 'SCHEDULED')
  const notReady = scheduled.filter((t) => t.notReady.length > 0).length
  const noConductor = scheduled.filter((t) => !t.conductorId).length
  const needsWork = (t: TripSummary) => t.status === 'SCHEDULED' && (t.notReady.length > 0 || !t.conductorId || new Date(t.departureAt) <= new Date())
  const routes = [...new Set(all.map((t) => t.routeName))].sort()
  const shown = all.filter((t) => (!route || t.routeName === route) && (show === 'all' || needsWork(t)))
  const loaded = !!trips.data

  return (
    <Stack gap={20}>
      <DayBar day={day} setDay={setDay} />

      <KpiStrip label="This day">
        <Kpi label="Trips" value={loaded ? running.length : '–'} hint={`${all.length - running.length} cancelled`} />
        <Kpi label="Ready to leave" value={loaded ? scheduled.length - notReady : '–'} hint="Bus and driver on" />
        <Kpi label="Can’t leave yet" value={loaded ? notReady : '–'} warn={notReady > 0} hint="Missing a bus or a driver" />
        <Kpi label="No conductor" value={loaded ? noConductor : '–'} warn={noConductor > 0} hint="Still to be given one" />
        <Kpi label="Tickets sold" value={loaded ? running.reduce((n, t) => n + t.ticketsSold, 0) : '–'} hint="On this day’s trips" />
      </KpiStrip>

      <Panel title={dayName(day, { weekday: 'long', day: 'numeric', month: 'long' })}
        sub={manage ? 'Choose a bus, a driver and a conductor for each trip; changes save at once' : 'Departures in time order'} bodyless
        action={
          <Group gap="sm" wrap="wrap">
            <SegmentedControl size="xs" value={show} onChange={(v) => setShow(v as 'all' | 'attention')}
              data={[{ value: 'all', label: 'All trips' }, { value: 'attention', label: 'Needs attention' }]} />
            <Select size="xs" w={190} placeholder="All routes" clearable value={route} onChange={setRoute} data={routes} aria-label="Route" />
          </Group>
        }>
        {trips.error && <div className="ws-panel-body"><ApiError error={trips.error} /></div>}
        {error && <div className="ws-panel-body"><ApiError error={error} /></div>}
        {loaded && shown.length === 0 ? (
          <div className="ws-panel-body">
            <div className="empty-state"><IconRoute size={32} stroke={1.4} />
              <Text size="sm">{all.length === 0 ? 'No trips on this day.' : 'Nothing needs attention on this day.'}</Text></div>
          </div>
        ) : (
          <div className="ws-scroll">
            <table className="ws-table trips-table">
              <thead><tr><th>Departs</th><th>Route</th><th>Bus</th><th>Crew</th><th className="right">Tickets</th><th>Status</th><th /></tr></thead>
              <tbody>
                {shown.map((t) => {
                  const state = tripState(t)
                  const editable = manage && t.status === 'SCHEDULED'
                  return (
                    <tr key={t.id} className={t.status === 'CANCELLED' ? 'is-cancelled' : undefined}>
                      <td>
                        <div className="trip-time">{timeOf(t.departureAt)}</div>
                        <Text size="xs" c="dimmed">arrives {timeOf(t.arrivalAt)}</Text>
                      </td>
                      <td>
                        <Text size="sm" fw={600}>{t.routeName}</Text>
                        <Group gap={6}><Text size="xs" c="dimmed">{t.busTypeName}</Text>{t.extra && <Badge size="xs" variant="light">Extra</Badge>}</Group>
                      </td>
                      <td>
                        {editable ? (
                          <Select size="xs" w={170} placeholder="Choose a bus" value={t.busId} aria-label="Bus"
                            error={!t.busId || undefined}
                            data={(buses.data ?? []).filter((b) => b.active).map((b) => ({ value: b.id, label: `${b.registrationNumber} · ${b.seatCount} seats` }))}
                            onChange={(v) => v && v !== t.busId && assignBus.mutate({ trip: t, busId: v })} />
                        ) : <Text size="sm">{t.busRegistration ?? '—'}</Text>}
                      </td>
                      <td>
                        <Stack gap={6}>
                          <CrewSlot token={token} label="Driver" personId={t.driverId} name={t.driverName} editable={editable} required
                            options={(drivers.data ?? []).filter((d) => d.active || d.id === t.driverId).map((d) => ({ value: d.id, label: d.fullName }))}
                            empty="No drivers yet: add them under Drivers and conductors"
                            onChange={(v) => assignDriver.mutate({ trip: t, driverId: v })} />
                          <CrewSlot token={token} label="Conductor" personId={t.conductorId} name={t.conductorName} editable={editable}
                            options={(conductors.data ?? []).map((c) => ({ value: c.id, label: c.name }))
                              .concat(t.conductorId && !(conductors.data ?? []).some((c) => c.id === t.conductorId) ? [{ value: t.conductorId, label: t.conductorName ?? 'Former conductor' }] : [])}
                            empty="No conductors: give staff the Conductor role under Your staff"
                            onChange={(v) => assignConductor.mutate({ trip: t, conductorId: v })} />
                        </Stack>
                      </td>
                      <td className="right">
                        <Text size="sm" fw={700}>{t.ticketsSold}</Text>
                        <Text size="xs" c="dimmed">{t.seatCount} seats</Text>
                      </td>
                      <td>
                        <Pill tone={state.tone}>{state.text}</Pill>
                        {state.note && <Text size="xs" c="dimmed" mt={4} maw={220}>{state.note}</Text>}
                      </td>
                      <td className="right">
                        {editable && (
                          <Menu position="bottom-end" withinPortal>
                            <Menu.Target><ActionIcon variant="subtle" color="gray" aria-label={`More for the ${timeOf(t.departureAt)} ${t.routeName}`}><IconDots size={18} /></ActionIcon></Menu.Target>
                            <Menu.Dropdown>
                              <Menu.Item color="red" leftSection={<IconBan size={16} />} onClick={() => setCancelling(t)}>Cancel this trip</Menu.Item>
                            </Menu.Dropdown>
                          </Menu>
                        )}
                      </td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </Panel>
      {cancelling && <CancelTripDialog token={token} trip={cancelling} onClose={() => { setCancelling(null); changed() }} />}
    </Stack>
  )
}

function CrewSlot({ token, label, personId, name, editable, required = false, options, empty, onChange }: {
  token: string; label: string; personId: string | null; name: string | null; editable: boolean; required?: boolean
  options: { value: string; label: string }[]; empty: string; onChange: (id: string) => void
}) {
  return (
    <div className="crew-slot">
      <CrewAvatar token={token} personId={personId} name={name} size={28} />
      {editable ? (
        <Select size="xs" w={190} searchable placeholder={`Choose a ${label.toLowerCase()}`} value={personId} aria-label={label}
          error={(required && !personId) || undefined} nothingFoundMessage={empty} data={options}
          onChange={(v) => v && v !== personId && onChange(v)} />
      ) : (
        <div><Text size="xs" c="dimmed" lh={1.1}>{label}</Text><Text size="sm" fw={600} lh={1.3}>{name ?? '—'}</Text></div>
      )}
    </div>
  )
}

function CancelTripDialog({ token, trip, onClose }: { token: string; trip: TripSummary; onClose: () => void }) {
  const [reason, setReason] = useState('')
  const cancel = useMutation({ mutationFn: () => api.cancelTrip(token, trip.id, trip.version, reason.trim()), onSuccess: onClose })
  return (
    <Modal opened onClose={onClose} centered title={<Text fw={700}>Cancel the {timeOf(trip.departureAt)} {trip.routeName}?</Text>}>
      <Text size="sm" c="dimmed">{trip.ticketsSold > 0
        ? `All ${trip.ticketsSold} passengers are told. Each can move to another trip free of charge or get a full refund at the counter.`
        : 'No tickets have been sold for this trip.'}</Text>
      <Textarea mt="md" label="Reason" required placeholder="The bus broke down" value={reason} onChange={(e) => setReason(e.currentTarget.value)} autosize minRows={2} />
      {cancel.error && <ApiError error={cancel.error} />}
      <Group justify="flex-end" mt="md">
        <Button variant="default" onClick={onClose}>Keep the trip</Button>
        <Button color="red" disabled={!reason.trim()} loading={cancel.isPending} onClick={() => cancel.mutate()}>Cancel trip</Button>
      </Group>
    </Modal>
  )
}

function ExtraTripDialog({ token, day, onClose }: { token: string; day: string; onClose: (day?: string) => void }) {
  const qc = useQueryClient()
  const routes = useQuery({ queryKey: ['network', 'routes'], queryFn: () => api.routes(token) })
  const types = useQuery({ queryKey: ['network', 'bus-types'], queryFn: () => api.busTypes(token) })
  const [form, setForm] = useState<{ routeId: string | null; date: string; time: string; busTypeId: string | null }>(
    { routeId: null, date: day < zambiaToday() ? zambiaToday() : day, time: '10:00', busTypeId: null })
  const add = useMutation({
    mutationFn: () => api.addExtraTrip(token, { routeId: form.routeId!, departure: `${form.date}T${form.time}`, busTypeId: form.busTypeId! }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['trips'] }); onClose(form.date) },
  })
  return (
    <Modal opened onClose={() => onClose()} title={<Text fw={700}>Add an extra trip</Text>}>
      <Stack gap="sm">
        <Text size="sm" c="dimmed">A one-off departure, for a busy day. It goes on sale at once; put a bus and a crew on it afterwards.</Text>
        <Select label="Route" required placeholder="Choose a route" data={(routes.data ?? []).filter((r) => r.active).map((r) => ({ value: r.id, label: r.name }))}
          value={form.routeId} onChange={(v) => setForm({ ...form, routeId: v })} />
        <SimpleGrid cols={2} spacing="sm">
          <TextInput label="Day" type="date" required value={form.date} min={zambiaToday()} onChange={(e) => setForm({ ...form, date: e.currentTarget.value })} />
          <TextInput label="Departs at" type="time" required value={form.time} onChange={(e) => setForm({ ...form, time: e.currentTarget.value })} />
        </SimpleGrid>
        <Select label="Bus type" required placeholder="Choose a bus type" data={(types.data ?? []).filter((t) => t.active).map((t) => ({ value: t.id, label: `${t.name} · ${t.seatCount} seats` }))}
          value={form.busTypeId} onChange={(v) => setForm({ ...form, busTypeId: v })} />
        {add.error && <ApiError error={add.error} />}
        <Group justify="flex-end" mt="xs">
          <Button variant="default" onClick={() => onClose()}>Cancel</Button>
          <Button color="teal" disabled={!form.routeId || !form.busTypeId || !form.date || !form.time} loading={add.isPending} onClick={() => add.mutate()}>Add trip</Button>
        </Group>
      </Stack>
    </Modal>
  )
}

// --- the timetable ---------------------------------------------------------------------

function DayDots({ days }: { days: string[] }) {
  return (
    <span className="daydots" aria-label={days.length === 7 ? 'Every day' : days.map((d) => d.charAt(0) + d.slice(1).toLowerCase()).join(', ')}>
      {DAYS.map((d) => <span key={d} className={days.includes(d) ? 'on' : undefined} aria-hidden>{d.charAt(0)}</span>)}
    </span>
  )
}

function TimetableList({ token, manage, timetables, error, onAdd }: {
  token: string; manage: boolean; timetables: Timetable[] | undefined; error: Error | null; onAdd: () => void
}) {
  const [showEnded, setShowEnded] = useState(false)
  const [ending, setEnding] = useState<Timetable | null>(null)
  const [result, setResult] = useState<string | null>(null)
  const list = timetables ?? []
  const ended = list.filter((t) => !t.active)
  const shown = list.filter((t) => t.active || showEnded)
  const byRoute = [...new Set(shown.map((t) => t.routeName))].sort()
    .map((name) => ({ name, lines: shown.filter((t) => t.routeName === name).sort((a, b) => a.departureTime.localeCompare(b.departureTime)) }))
  const active = list.filter((t) => t.active)
  const daily = active.reduce((n, t) => n + t.days.length, 0)

  return (
    <Stack gap={20}>
      <KpiStrip label="Timetable">
        <Kpi label="Departures" value={timetables ? active.length : '–'} hint="Lines on the timetable" />
        <Kpi label="Routes served" value={timetables ? new Set(active.map((t) => t.routeId)).size : '–'} hint="With at least one departure" />
        <Kpi label="Trips a week" value={timetables ? daily : '–'} hint="Created 30 days ahead" />
        <Kpi label="Ended" value={timetables ? ended.length : '–'} hint="Kept for the record" />
      </KpiStrip>

      {result && <Alert color="teal" withCloseButton onClose={() => setResult(null)}>{result}</Alert>}
      {error && <ApiError error={error} />}

      <Panel title="Your timetable" sub="By route, in departure order" bodyless
        action={ended.length > 0 && (
          <SegmentedControl size="xs" value={showEnded ? 'all' : 'active'} onChange={(v) => setShowEnded(v === 'all')}
            data={[{ value: 'active', label: 'Running' }, { value: 'all', label: `Include ended (${ended.length})` }]} />
        )}>
        {timetables && shown.length === 0 ? (
          <div className="ws-panel-body">
            <div className="empty-state"><IconCalendarTime size={32} stroke={1.4} />
              <Text size="sm">Nothing on the timetable yet.</Text>
              {manage && <Button size="xs" variant="light" onClick={onAdd}>Add the first departure</Button>}</div>
          </div>
        ) : (
          <div className="ws-scroll">
            <table className="ws-table">
              <thead><tr><th>Departs</th><th>Runs on</th><th>Bus type</th><th>Since</th><th>Status</th><th /></tr></thead>
              {byRoute.map((group) => (
                <tbody key={group.name}>
                  <tr className="group-row"><td colSpan={6}><IconRoute size={14} /> {group.name}
                    <Text span size="xs" c="dimmed" ml={8}>{group.lines.filter((t) => t.active).length} departures</Text></td></tr>
                  {group.lines.map((t) => (
                    <tr key={t.id} className={t.active ? undefined : 'is-cancelled'}>
                      <td><span className="trip-time">{t.departureTime.slice(0, 5)}</span></td>
                      <td><Group gap={10} wrap="nowrap"><DayDots days={t.days} />
                        <Text size="xs" c="dimmed">{t.days.length === 7 ? 'Every day' : `${t.days.length} days a week`}</Text></Group></td>
                      <td>{t.busTypeName}</td>
                      <td>{dayName(t.validFrom, { day: 'numeric', month: 'short', year: 'numeric' })}</td>
                      <td>{t.active ? <Pill tone="ok">Running</Pill> : <Pill tone="muted">Ended {t.validUntil && dayName(t.validUntil, { day: 'numeric', month: 'short' })}</Pill>}</td>
                      <td className="right">{manage && t.active && (
                        <Menu position="bottom-end" withinPortal>
                          <Menu.Target><ActionIcon variant="subtle" color="gray" aria-label={`More for the ${t.departureTime.slice(0, 5)} ${t.routeName}`}><IconDots size={18} /></ActionIcon></Menu.Target>
                          <Menu.Dropdown>
                            <Menu.Item color="red" leftSection={<IconBan size={16} />} onClick={() => setEnding(t)}>End this departure</Menu.Item>
                          </Menu.Dropdown>
                        </Menu>
                      )}</td>
                    </tr>
                  ))}
                </tbody>
              ))}
            </table>
          </div>
        )}
      </Panel>
      {ending && <EndTimetableDialog token={token} line={ending} onClose={(message) => { setEnding(null); if (message) setResult(message) }} />}
    </Stack>
  )
}

function EndTimetableDialog({ token, line, onClose }: { token: string; line: Timetable; onClose: (message?: string) => void }) {
  const qc = useQueryClient()
  const end = useMutation({
    mutationFn: () => api.endTimetable(token, line.id, line.version),
    onSuccess: (r) => {
      qc.invalidateQueries({ queryKey: ['timetables'] }); qc.invalidateQueries({ queryKey: ['trips'] })
      onClose(`The ${line.departureTime.slice(0, 5)} ${line.routeName} has ended. ${r.tripsCancelled} trips without tickets were cancelled`
        + (r.tripsKeptWithTickets > 0 ? `; ${r.tripsKeptWithTickets} with tickets still run (cancel them under Trips by day if needed).` : '.'))
    },
  })
  return (
    <Modal opened onClose={() => onClose()} centered title={<Text fw={700}>End the {line.departureTime.slice(0, 5)} {line.routeName}?</Text>}>
      <Text size="sm" c="dimmed">No new trips are created for it. Its trips still to come are cancelled, except those with tickets sold: they keep running until you cancel them.</Text>
      {end.error && <ApiError error={end.error} />}
      <Group justify="flex-end" mt="md">
        <Button variant="default" onClick={() => onClose()}>Keep it</Button>
        <Button color="red" loading={end.isPending} onClick={() => end.mutate()}>End departure</Button>
      </Group>
    </Modal>
  )
}

function TimetableDialog({ token, onClose }: { token: string; onClose: () => void }) {
  const qc = useQueryClient()
  const routes = useQuery({ queryKey: ['network', 'routes'], queryFn: () => api.routes(token) })
  const types = useQuery({ queryKey: ['network', 'bus-types'], queryFn: () => api.busTypes(token) })
  const [form, setForm] = useState<{ routeId: string | null; departureTime: string; days: string[]; busTypeId: string | null }>(
    { routeId: null, departureTime: '06:00', days: [...DAYS], busTypeId: null })
  const create = useMutation({
    mutationFn: () => api.createTimetable(token, { routeId: form.routeId!, departureTime: form.departureTime, days: form.days, busTypeId: form.busTypeId!, validFrom: zambiaToday() }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['timetables'] }); qc.invalidateQueries({ queryKey: ['trips'] }); onClose() },
  })
  const noRoutes = routes.data?.every((r) => !r.active)
  const noTypes = types.data?.every((t) => !t.active)
  return (
    <Modal opened onClose={onClose} size="lg" title={<Text fw={700}>Add a departure to the timetable</Text>}>
      <Stack gap="sm">
        {(noRoutes || noTypes) && <MissingSetup what={noRoutes ? 'You have no routes yet, so there is nothing to put on the timetable.'
          : 'You have no bus types yet (the seat layout of your buses).'} to="/network" where="Routes and buses" />}
        <Text size="sm" c="dimmed">TransitHub creates a trip on each chosen day for the next 30 days, and keeps going. Trips go on sale straight away.</Text>
        <SimpleGrid cols={{ base: 1, sm: 3 }} spacing="sm">
          <Select label="Route" required placeholder="Choose a route" nothingFoundMessage="No routes yet"
            data={(routes.data ?? []).filter((r) => r.active).map((r) => ({ value: r.id, label: r.name }))}
            value={form.routeId} onChange={(v) => setForm({ ...form, routeId: v })} />
          <TextInput label="Departs at" type="time" required value={form.departureTime} onChange={(e) => setForm({ ...form, departureTime: e.currentTarget.value })} />
          <Select label="Bus type" required placeholder="Choose a bus type"
            data={(types.data ?? []).filter((t) => t.active).map((t) => ({ value: t.id, label: `${t.name} · ${t.seatCount} seats` }))}
            value={form.busTypeId} onChange={(v) => setForm({ ...form, busTypeId: v })} />
        </SimpleGrid>
        <div>
          <Text size="sm" fw={500} mb={6}>Runs on</Text>
          <Chip.Group multiple value={form.days} onChange={(days) => setForm({ ...form, days })}>
            <Group gap={6}>{DAYS.map((d) => <Chip key={d} value={d} size="sm" color="teal">{short(d)}</Chip>)}</Group>
          </Chip.Group>
        </div>
        {create.error && <ApiError error={create.error} />}
        <Group justify="flex-end" mt="xs">
          <Button variant="default" onClick={onClose}>Cancel</Button>
          <Button color="teal" disabled={!form.routeId || !form.busTypeId || form.days.length === 0 || !form.departureTime}
            loading={create.isPending} onClick={() => create.mutate()}>Add to timetable</Button>
        </Group>
      </Stack>
    </Modal>
  )
}
