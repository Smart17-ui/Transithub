import { useState } from 'react'
import { Anchor, Group, Select, Stack, Text, TextInput } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { IconUsersGroup } from '@tabler/icons-react'
import { api } from '../api/client'
import type { TripSummary } from '../api/types'
import { ApiError, useMe } from '../components/common'
import { CrewAvatar } from '../components/CrewAvatar'
import { PageHeader } from '../components/PageHeader'
import { Kpi, KpiStrip, Panel, Pill, type Tone } from '../components/Panels'
import { LIVE } from '../lib/live'
import { timeOf, zambiaToday } from '../lib/ticketing'

/**
 * Crew (decision of 4 December 2026): who works each trip on a day, by bus. The driver and the
 * conductor with their phone numbers, so a manager can call the crew of a bus. Crews are put on
 * trips under Timetable and trips.
 */
const dayOf = (iso: string) => new Intl.DateTimeFormat('en-GB', { weekday: 'long', day: 'numeric', month: 'long' }).format(new Date(iso + 'T12:00:00Z'))

function readiness(t: TripSummary): { tone: Tone; text: string } {
  if (t.status === 'CANCELLED') return { tone: 'muted', text: 'Cancelled' }
  if (t.status !== 'SCHEDULED') return { tone: 'ok', text: t.status === 'DEPARTED' ? 'Departed' : 'Completed' }
  if (t.notReady.length > 0) return { tone: 'warn', text: 'Can’t leave yet' }
  if (!t.conductorId) return { tone: 'info', text: 'No conductor' }
  return { tone: 'ok', text: 'Full crew' }
}

export function CrewPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const [day, setDay] = useState(zambiaToday())
  const [bus, setBus] = useState<string | null>(null)
  const trips = useQuery({ queryKey: ['trips', day], queryFn: () => api.trips(token, day, day), ...LIVE })
  const all = trips.data ?? []
  const running = all.filter((t) => t.status !== 'CANCELLED')
  const buses = [...new Map(all.filter((t) => t.busId).map((t) => [t.busId!, t.busRegistration!])).entries()]
    .sort((a, b) => a[1].localeCompare(b[1]))
  const shown = all.filter((t) => !bus || t.busId === bus)
  const fullCrew = running.filter((t) => t.driverId && t.conductorId).length
  const noDriver = running.filter((t) => t.status === 'SCHEDULED' && !t.driverId).length
  const noConductor = running.filter((t) => t.status === 'SCHEDULED' && !t.conductorId).length
  const people = new Set(running.flatMap((t) => [t.driverId, t.conductorId]).filter(Boolean)).size

  return (
    <Stack gap={20}>
      <PageHeader icon={IconUsersGroup} section="Operations" title="Crew"
        description="Who drives and who conducts each bus on a day, with their phone numbers."
        actions={can('trip.manage') && <Anchor component={Link} to="/trips" size="sm" fw={600}>Put crews on trips →</Anchor>} />
      {trips.error && <ApiError error={trips.error} />}

      <KpiStrip label="Crews on this day">
        <Kpi label="Trips" value={trips.data ? running.length : '–'} hint={`${all.length - running.length} cancelled`} />
        <Kpi label="Full crew" value={trips.data ? fullCrew : '–'} hint="Driver and conductor" />
        <Kpi label="No driver" value={trips.data ? noDriver : '–'} warn={noDriver > 0} hint="Can’t leave until one is put on" />
        <Kpi label="No conductor" value={trips.data ? noConductor : '–'} warn={noConductor > 0} hint="Still to be given one" />
        <Kpi label="People working" value={trips.data ? people : '–'} hint="Drivers and conductors" />
      </KpiStrip>

      <Panel title={dayOf(day)} sub={bus ? 'Trips of one bus' : 'All trips, by departure time'} bodyless
        action={
          <Group gap="sm" wrap="wrap">
            <Select placeholder="All buses" clearable w={170} value={bus} onChange={setBus}
              data={buses.map(([value, label]) => ({ value, label }))} aria-label="Bus" />
            <TextInput type="date" value={day} aria-label="Day"
              onChange={(e) => { if (e.currentTarget.value) { setDay(e.currentTarget.value); setBus(null) } }} />
          </Group>
        }>
        {trips.data && shown.length === 0 ? (
          <div className="ws-panel-body"><Text size="sm" c="dimmed">No trips on this day.</Text></div>
        ) : (
          <div className="ws-scroll">
            <table className="ws-table">
              <thead><tr><th>Departs</th><th>Route</th><th>Bus</th><th>Driver</th><th>Conductor</th><th>Status</th></tr></thead>
              <tbody>
                {shown.map((t) => {
                  const r = readiness(t)
                  return (
                    <tr key={t.id} style={t.status === 'CANCELLED' ? { opacity: 0.6 } : undefined}>
                      <td><b>{timeOf(t.departureAt)}</b><Text size="xs" c="dimmed">arrives {timeOf(t.arrivalAt)}</Text></td>
                      <td>{t.routeName}</td>
                      <td>{t.busRegistration ?? <Text span size="sm" fw={600} c="var(--warn)">No bus</Text>}<Text size="xs" c="dimmed">{t.busTypeName}</Text></td>
                      <td>
                        {t.driverName ? <Group gap="sm" wrap="nowrap"><CrewAvatar token={token} personId={t.driverId} name={t.driverName} size={40} />
                          <div><Text size="sm" fw={600}>{t.driverName}</Text>{t.driverPhone && <Anchor href={`tel:${t.driverPhone.replace(/\s/g, '')}`} size="xs">{t.driverPhone}</Anchor>}</div></Group>
                          : <Text span size="sm" fw={600} c="var(--warn)">Not assigned</Text>}
                      </td>
                      <td>
                        {t.conductorName ? <Group gap="sm" wrap="nowrap"><CrewAvatar token={token} personId={t.conductorId} name={t.conductorName} size={40} />
                          <div><Text size="sm" fw={600}>{t.conductorName}</Text>{t.conductorPhone
                          ? <Anchor href={`tel:${t.conductorPhone.replace(/\s/g, '')}`} size="xs">{t.conductorPhone}</Anchor>
                          : <Text size="xs" c="dimmed">No phone on their profile</Text>}</div></Group>
                          : <Text span size="sm" c="dimmed">Not assigned</Text>}
                      </td>
                      <td><Pill tone={r.tone}>{r.text}</Pill>{t.status === 'SCHEDULED' && t.notReady.length > 0 && <Text size="xs" c="dimmed" mt={2}>{t.notReady.join(', ')}</Text>}</td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </Panel>
    </Stack>
  )
}
