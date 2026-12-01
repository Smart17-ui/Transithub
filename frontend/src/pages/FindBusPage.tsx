import { useState, type FormEvent } from 'react'
import { ActionIcon, Autocomplete, Badge, Button, Group, Paper, Stack, Text, TextInput } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { IconArrowsExchange, IconBus, IconMapPin } from '@tabler/icons-react'
import { api } from '../api/client'
import type { TripOffer } from '../api/types'
import { ApiError } from '../components/common'
import { PublicPage } from '../components/PublicPage'
import { kwacha, timeOf, zambiaToday } from '../lib/ticketing'

/**
 * The public marketplace (Release 3 §5.2): find a bus by town and date across the bus
 * companies selling on TransitHub. No sign-in. Seats shown are shared with the companies'
 * ticket offices, so a free seat here is free there too.
 */
export function FindBusPage() {
  const [params, setParams] = useSearchParams()
  const from = params.get('from') ?? ''
  const to = params.get('to') ?? ''
  const date = params.get('date') ?? zambiaToday()
  const searched = !!from && !!to

  const results = useQuery({
    queryKey: ['public-trips', from, to, date],
    queryFn: () => api.publicTrips(from, to, date),
    enabled: searched,
  })

  return (
    <PublicPage eyebrow="Find a bus" title="Where are you going?"
      lead="Compare departure times, fares and free seats across bus companies checked by TransitHub."
      aside={<SearchForm initial={{ from, to, date }} onSearch={(q) => setParams(q)} />}>
      <section className="landing-section" aria-label="Buses found">
        {!searched && <Text c="dimmed">Choose where you are travelling from and to, and the day you want to travel.</Text>}
        {results.error && <ApiError error={results.error} />}
        {results.isFetching && <Text c="dimmed">Looking for buses…</Text>}
        {results.data && (
          <Stack gap="md">
            <Text fw={700} size="lg">
              {results.data.length === 0 ? 'No buses found' : `${results.data.length} bus${results.data.length === 1 ? '' : 'es'}`} from {from} to {to}, {dayLabel(date)}
            </Text>
            {results.data.length === 0 && (
              <Text c="dimmed">Try another day, or a nearby town. More bus companies are joining TransitHub.</Text>
            )}
            {results.data.map((o) => <Offer key={`${o.tripId}-${o.fromPosition}-${o.toPosition}`} offer={o} />)}
          </Stack>
        )}
      </section>
    </PublicPage>
  )
}

export function SearchForm({ initial, onSearch, inline = false }: {
  initial: { from: string; to: string; date: string }
  onSearch: (q: { from: string; to: string; date: string }) => void
  /** One row (landing hero) instead of stacked fields. */
  inline?: boolean
}) {
  const towns = useQuery({ queryKey: ['public-towns'], queryFn: api.publicTowns, staleTime: 5 * 60_000 })
  const [from, setFrom] = useState(initial.from)
  const [to, setTo] = useState(initial.to)
  const [date, setDate] = useState(initial.date)
  const today = zambiaToday()
  const last = zambiaToday(new Date(Date.now() + 31 * 86_400_000))
  const same = !!from.trim() && from.trim().toLowerCase() === to.trim().toLowerCase()
  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (from.trim() && to.trim() && !same) onSearch({ from: from.trim(), to: to.trim(), date })
  }
  if (inline) {
    return (
      <Paper component="form" onSubmit={submit} className="bus-search bus-search-inline" radius="lg" p="sm">
        <Autocomplete label="From" placeholder="e.g. Lusaka" data={towns.data ?? []} value={from} onChange={setFrom}
          leftSection={<IconMapPin size={16} />} />
        <ActionIcon variant="light" color="teal" radius="xl" aria-label="Swap from and to" className="bus-search-swap"
          onClick={() => { setFrom(to); setTo(from) }}><IconArrowsExchange size={16} /></ActionIcon>
        <Autocomplete label="To" placeholder="e.g. Livingstone" data={towns.data ?? []} value={to} onChange={setTo}
          leftSection={<IconMapPin size={16} />} error={same ? 'Choose a different town' : undefined} />
        <TextInput label="Date" type="date" value={date} min={today} max={last} onChange={(e) => setDate(e.currentTarget.value || today)} />
        <Button type="submit" color="teal" size="md" className="bus-search-go" disabled={!from.trim() || !to.trim() || same}>Find buses</Button>
      </Paper>
    )
  }
  return (
    <Paper component="form" onSubmit={submit} className="bus-search" radius="lg" p="lg">
      <Stack gap="sm">
        <Autocomplete label="From" placeholder="e.g. Lusaka" data={towns.data ?? []} value={from} onChange={setFrom}
          leftSection={<IconMapPin size={16} />} />
        <Group justify="center" my={-6}>
          <ActionIcon variant="light" color="teal" radius="xl" aria-label="Swap from and to" onClick={() => { setFrom(to); setTo(from) }}>
            <IconArrowsExchange size={16} />
          </ActionIcon>
        </Group>
        <Autocomplete label="To" placeholder="e.g. Livingstone" data={towns.data ?? []} value={to} onChange={setTo}
          leftSection={<IconMapPin size={16} />} error={same ? 'Choose a different town' : undefined} />
        <TextInput label="Travel date" type="date" value={date} min={today} max={last} onChange={(e) => setDate(e.currentTarget.value || today)} />
        <Button type="submit" color="teal" radius="xl" size="md" disabled={!from.trim() || !to.trim() || same}>Find buses</Button>
      </Stack>
    </Paper>
  )
}

function Offer({ offer: o }: { offer: TripOffer }) {
  const minutes = Math.round((new Date(o.arrivesAt).getTime() - new Date(o.departsAt).getTime()) / 60_000)
  return (
    <Paper className="panel panel-interactive bus-offer" radius="lg" p="lg">
      <div className="bus-offer-head">
        <Group gap={8} wrap="nowrap"><IconBus size={20} /><Text fw={800} size="lg">{o.companyName}</Text></Group>
        <Text size="xs" c="dimmed">{o.routeName}</Text>
      </div>
      <div className="bus-offer-times">
        <div>
          <Text fw={800} size="xl">{timeOf(o.departsAt)}</Text>
          <Text size="sm">{o.fromStop}</Text>
        </div>
        <div className="bus-offer-line" aria-hidden><Text size="xs" c="dimmed">{Math.floor(minutes / 60)} h {minutes % 60 ? `${minutes % 60} min` : ''}</Text></div>
        <div>
          <Text fw={800} size="xl">{timeOf(o.arrivesAt)}</Text>
          <Text size="sm">{o.toStop}</Text>
        </div>
      </div>
      <div className="bus-offer-buy">
        <Text fw={800} size="xl">{kwacha(o.adultFare)}</Text>
        {o.childFare != null && <Text size="xs" c="dimmed">Child {kwacha(o.childFare)}</Text>}
        {o.freeSeats === 0
          ? <Badge color="gray" variant="light">Full</Badge>
          : <Badge color={o.freeSeats <= 5 ? 'orange' : 'teal'} variant="light">{o.freeSeats} seat{o.freeSeats === 1 ? '' : 's'} left</Badge>}
        <Button mt="xs" radius="xl" color="teal" disabled={o.freeSeats === 0} component={Link}
          to={`/find-a-bus/${o.tripId}?from=${o.fromPosition}&to=${o.toPosition}`}>Choose seats</Button>
      </div>
    </Paper>
  )
}

function dayLabel(date: string) {
  const d = new Date(`${date}T12:00:00`)
  return new Intl.DateTimeFormat('en-GB', { weekday: 'long', day: 'numeric', month: 'long' }).format(d)
}
