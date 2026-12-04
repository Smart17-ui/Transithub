import { useState, type ChangeEvent } from 'react'
import { Button, Group, Modal, SimpleGrid, Stack, Switch, Text, TextInput } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { IconPlus, IconSteeringWheel } from '@tabler/icons-react'
import { api } from '../api/client'
import type { Conductor, Driver, DriverDetails } from '../api/types'
import { ApiError } from '../components/common'
import { CrewAvatar, CrewPhotoEditor } from '../components/CrewAvatar'
import { PageHeader } from '../components/PageHeader'
import { Kpi, KpiStrip, Panel, Pill, type Tone } from '../components/Panels'
import { zambiaToday } from '../lib/ticketing'

/**
 * Drivers (Release 4 step 1, R4-1..R4-4): the company's list of drivers with their driving
 * licence and PSV permit. A driver is a record of a person, not a sign-in. Expiry dates
 * decide which trips a driver may take; a driver still on trips to come can't be taken off.
 * Conductors are staff sign-ins with the Conductor role; here they get their photo (step 3).
 */
const dateOf = (iso: string) => new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', year: 'numeric' }).format(new Date(iso + 'T12:00:00Z'))

function papers(d: Driver, today: string): { tone: Tone; text: string } {
  if (!d.active) return { tone: 'muted', text: 'Off the list' }
  const first = d.licenceExpiresOn < d.psvExpiresOn ? d.licenceExpiresOn : d.psvExpiresOn
  if (first < today) return { tone: 'bad', text: 'Papers expired' }
  if (d.papersWarning) return { tone: 'warn', text: 'Expires soon' }
  return { tone: 'ok', text: 'Papers valid' }
}

export function DriversPage({ token }: { token: string }) {
  const drivers = useQuery({ queryKey: ['drivers'], queryFn: () => api.drivers(token) })
  const conductors = useQuery({ queryKey: ['conductors'], queryFn: () => api.conductors(token) })
  const [editing, setEditing] = useState<Driver | 'new' | null>(null)
  const [photoOf, setPhotoOf] = useState<Conductor | null>(null)
  const today = zambiaToday()
  const list = drivers.data ?? []
  const active = list.filter((d) => d.active)
  const soon = active.filter((d) => papers(d, today).tone === 'warn').length
  const expired = active.filter((d) => papers(d, today).tone === 'bad').length

  return (
    <Stack gap={20}>
      <PageHeader icon={IconSteeringWheel} section="Operations" title="Drivers and conductors"
        description="Your crew, with their photos. A trip can only leave with a driver whose driving licence and PSV permit are valid until it arrives."
        actions={<Button color="navy" leftSection={<IconPlus size={16} />} onClick={() => setEditing('new')}>Add a driver</Button>} />
      {drivers.error && <ApiError error={drivers.error} />}

      <KpiStrip>
        <Kpi label="Drivers" value={drivers.data ? active.length : '–'} hint={`${list.length - active.length} off the list`} />
        <Kpi label="On trips to come" value={drivers.data ? active.filter((d) => d.upcomingTrips > 0).length : '–'}
          hint={`${active.reduce((n, d) => n + d.upcomingTrips, 0)} trips in all`} />
        <Kpi label="Papers running out" value={drivers.data ? soon : '–'} warn={soon > 0} hint="Within the next 30 days" />
        <Kpi label="Papers expired" value={drivers.data ? expired : '–'} warn={expired > 0} hint="Can't be put on a trip" />
      </KpiStrip>

      <Panel title="All drivers" sub="Sorted by name; drivers taken off the list are shown last" bodyless>
        {list.length === 0 && drivers.data ? (
          <div className="ws-panel-body">
            <div className="empty-state"><IconSteeringWheel size={32} stroke={1.4} />
              <Text size="sm">No drivers yet. Add your drivers so you can put one on each trip.</Text></div>
          </div>
        ) : (
          <div className="ws-scroll">
            <table className="ws-table">
              <thead><tr>
                <th>Driver</th><th>Phone</th><th>Licence</th><th>Licence expires</th><th>PSV permit expires</th>
                <th className="right">Trips to come</th><th>Status</th><th />
              </tr></thead>
              <tbody>
                {list.map((d) => {
                  const p = papers(d, today)
                  return (
                    <tr key={d.id} style={d.active ? undefined : { opacity: 0.6 }}>
                      <td><Group gap="sm" wrap="nowrap"><CrewAvatar token={token} personId={d.id} name={d.fullName} size={36} />
                        <div><Text size="sm" fw={600}>{d.fullName}</Text><Text size="xs" c="dimmed">{d.employeeNumber}</Text></div></Group></td>
                      <td>{d.phone}</td>
                      <td>{d.licenceNumber} <Text span size="xs" c="dimmed">· class {d.licenceClass}</Text></td>
                      <td>{dateOf(d.licenceExpiresOn)}</td>
                      <td>{dateOf(d.psvExpiresOn)}</td>
                      <td className="right">{d.upcomingTrips}</td>
                      <td><Pill tone={p.tone}>{p.text}</Pill>{d.papersWarning && p.tone !== 'muted' && <Text size="xs" c="dimmed" mt={2}>{d.papersWarning}</Text>}</td>
                      <td className="right"><Button size="xs" variant="subtle" onClick={() => setEditing(d)}>Edit</Button></td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </Panel>

      <Panel title="Conductors" sub="Staff with the Conductor role. Add them, or give the role, under Your staff" bodyless>
        {conductors.error && <div className="ws-panel-body"><ApiError error={conductors.error} /></div>}
        {conductors.data?.length === 0 ? (
          <div className="ws-panel-body"><Text size="sm" c="dimmed">No conductors yet. Give a staff member the Conductor role under Your staff.</Text></div>
        ) : (
          <div className="ws-scroll">
            <table className="ws-table">
              <thead><tr><th>Conductor</th><th>Phone</th><th className="right">Trips to come</th><th /></tr></thead>
              <tbody>
                {(conductors.data ?? []).map((c) => (
                  <tr key={c.id}>
                    <td><Group gap="sm" wrap="nowrap"><CrewAvatar token={token} personId={c.id} name={c.name} size={36} />
                      <Text size="sm" fw={600}>{c.name}</Text></Group></td>
                    <td>{c.phone ?? <Text span size="sm" c="dimmed">Not on their profile</Text>}</td>
                    <td className="right">{c.upcomingTrips}</td>
                    <td className="right"><Button size="xs" variant="subtle" onClick={() => setPhotoOf(c)}>Photo</Button></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Panel>

      {photoOf && (
        <Modal opened onClose={() => setPhotoOf(null)} title={<Text fw={700}>Photo of {photoOf.name}</Text>}>
          <CrewPhotoEditor token={token} personId={photoOf.id} name={photoOf.name} />
        </Modal>
      )}
      {editing && <DriverDialog token={token} driver={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
    </Stack>
  )
}

function DriverDialog({ token, driver, onClose }: { token: string; driver: Driver | null; onClose: () => void }) {
  const qc = useQueryClient()
  const [number, setNumber] = useState(driver?.employeeNumber ?? '')
  const [form, setForm] = useState<DriverDetails>(driver
    ? { fullName: driver.fullName, phone: driver.phone, licenceNumber: driver.licenceNumber, licenceClass: driver.licenceClass, licenceExpiresOn: driver.licenceExpiresOn, psvExpiresOn: driver.psvExpiresOn }
    : { fullName: '', phone: '', licenceNumber: '', licenceClass: '', licenceExpiresOn: '', psvExpiresOn: '' })
  const [active, setActive] = useState(driver?.active ?? true)
  const save = useMutation({
    mutationFn: () => driver
      ? api.updateDriver(token, driver.id, { ...form, version: driver.version, active })
      : api.addDriver(token, { ...form, employeeNumber: number }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['drivers'] }); qc.invalidateQueries({ queryKey: ['overview'] }); onClose() },
  })
  const field = (key: keyof DriverDetails) => ({
    value: form[key], onChange: (e: ChangeEvent<HTMLInputElement>) => setForm({ ...form, [key]: e.currentTarget.value }),
  })
  const complete = (driver || number.trim()) && Object.values(form).every((v) => v.trim())
  return (
    <Modal opened onClose={onClose} size="lg" title={<Text fw={700}>{driver ? `Edit ${driver.fullName}` : 'Add a driver'}</Text>}>
      <Stack gap="sm">
        {driver && <CrewPhotoEditor token={token} personId={driver.id} name={driver.fullName} />}
        <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="sm">
          <TextInput label="Full name" required {...field('fullName')} />
          <TextInput label="Employee number" required disabled={!!driver} value={number} onChange={(e) => setNumber(e.currentTarget.value)}
            description={driver ? 'Can’t be changed' : 'Your own number for this driver'} />
          <TextInput label="Phone" required placeholder="0977 123456" {...field('phone')} />
          <div />
          <TextInput label="Driving licence number" required {...field('licenceNumber')} />
          <TextInput label="Licence class" required placeholder="C1" {...field('licenceClass')} />
          <TextInput label="Licence expires on" type="date" required {...field('licenceExpiresOn')} />
          <TextInput label="PSV permit expires on" type="date" required {...field('psvExpiresOn')} />
        </SimpleGrid>
        {driver && (
          <Switch checked={active} onChange={(e) => setActive(e.currentTarget.checked)} color="teal"
            label="On the list of drivers" description="Take a driver off the list when they leave. Put someone else on their trips first." />
        )}
        {save.error && <ApiError error={save.error} />}
        <Group justify="flex-end" mt="xs">
          <Button variant="default" onClick={onClose}>Cancel</Button>
          <Button color="teal" disabled={!complete} loading={save.isPending} onClick={() => save.mutate()}>{driver ? 'Save changes' : 'Add driver'}</Button>
        </Group>
      </Stack>
    </Modal>
  )
}
