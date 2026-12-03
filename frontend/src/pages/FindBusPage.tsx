import { useRef, useState, type FormEvent } from 'react'
import { Autocomplete, Badge, Button, Group, Paper, Stack, Text, TextInput } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link, useSearchParams } from 'react-router'
import { IconArrowsExchange, IconBus, IconCalendar, IconMapPin, IconPhone, IconSearch } from '@tabler/icons-react'
import { api } from '../api/client'
import { company } from '../brand/company'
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
      lead="Compare departure times, fares and free seats across bus companies approved by TransitHub."
      intro={<HowBookingWorks />}
      aside={<SearchForm initial={{ from, to, date }} onSearch={(q) => setParams(q)} />}>
      <section className="landing-section" aria-label="Buses found">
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

/** A short guide beside the search: three plain steps and where to get help. */
function HowBookingWorks() {
  const steps = [
    { title: 'Search', text: 'Choose your towns and the day you want to travel.' },
    { title: 'Choose your seat', text: 'Pick your seat on the bus. No account needed.' },
    { title: 'Pay with mobile money', text: 'MTN MoMo, Airtel Money or Zamtel Money. Your ticket arrives by SMS.' },
  ]
  return (
    <>
      <ol className="fb-how" aria-label="How booking works">
        {steps.map((s, i) => (
          <li key={s.title}>
            <span className="fb-how-num" aria-hidden>{i + 1}</span>
            <span><b>{s.title}</b><span>{s.text}</span></span>
          </li>
        ))}
      </ol>
      {company.phone && (
        <p className="fb-help">
          <IconPhone size={18} aria-hidden />
          Need help booking? Call <a href={`tel:${company.phone.replace(/\s/g, '')}`}>{company.phone}</a>
        </p>
      )}
    </>
  )
}

export function SearchForm({ initial, onSearch, inline = false }: {
  initial: { from: string; to: string; date: string }
  onSearch: (q: { from: string; to: string; date: string }) => void
  /** One row (home page hero); otherwise the same fields stacked in one column (Find a bus side panel). */
  inline?: boolean
}) {
  const towns = useQuery({ queryKey: ['public-towns'], queryFn: api.publicTowns, staleTime: 5 * 60_000 })
  const [from, setFrom] = useState(initial.from)
  const [to, setTo] = useState(initial.to)
  const [date, setDate] = useState(initial.date)
  const fromRef = useRef<HTMLInputElement>(null)
  const toRef = useRef<HTMLInputElement>(null)
  const today = zambiaToday()
  const last = zambiaToday(new Date(Date.now() + 31 * 86_400_000))
  const same = !!from.trim() && from.trim().toLowerCase() === to.trim().toLowerCase()
  // Home page: one row (From | Swap | To | Date | Search); Find a bus: the same fields in one column. The button always looks ready: pressing it
  // with a town missing puts the cursor in that field instead of doing nothing.
  const searchNow = (e: FormEvent) => {
    e.preventDefault()
    if (!from.trim()) { fromRef.current?.focus(); return }
    if (!to.trim() || same) { toRef.current?.focus(); return }
    onSearch({ from: from.trim(), to: to.trim(), date })
  }
  // Written for everyone, including older travellers: large type, plain labels, clear boxes,
  // the date in words (12/02 can be read two ways) and one-tap Today / Tomorrow.
  const tomorrow = zambiaToday(new Date(Date.now() + 86_400_000))
  const dateInWords = new Date(`${date}T12:00:00`).toLocaleDateString('en-GB', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' })
  return (
    <form onSubmit={searchNow} className={`hsearch ${inline ? '' : 'hsearch-stacked'}`} aria-labelledby="hsearch-title">
      <div className="hsearch-head">
        <h2 id="hsearch-title" className="hsearch-title">{inline ? 'Where are you travelling?' : 'Search for a bus'}</h2>
        <div className="hsearch-days" role="group" aria-label="Choose a day">
          <button type="button" className={`hsearch-day ${date === today ? 'is-on' : ''}`} aria-pressed={date === today}
            onClick={() => setDate(today)}>Today</button>
          <button type="button" className={`hsearch-day ${date === tomorrow ? 'is-on' : ''}`} aria-pressed={date === tomorrow}
            onClick={() => setDate(tomorrow)}>Tomorrow</button>
        </div>
      </div>
      <div className="hsearch-bar">
        <div className="hsearch-field">
          <label htmlFor="hsearch-from" className="hsearch-label">Leaving from</label>
          <Autocomplete id="hsearch-from" ref={fromRef} size="lg" placeholder="e.g. Lusaka" data={towns.data ?? []}
            value={from} onChange={setFrom} leftSection={<IconMapPin size={22} />} className="hsearch-input" />
        </div>
        <button type="button" className="hsearch-swap" onClick={() => { setFrom(to); setTo(from) }} aria-label="Swap the two towns">
          <IconArrowsExchange size={20} aria-hidden /><span>Swap</span>
        </button>
        <div className="hsearch-field">
          <label htmlFor="hsearch-to" className="hsearch-label">Going to</label>
          <Autocomplete id="hsearch-to" ref={toRef} size="lg" placeholder="e.g. Livingstone" data={towns.data ?? []}
            value={to} onChange={setTo} leftSection={<IconMapPin size={22} />} className="hsearch-input"
            error={same ? 'Choose a different town' : undefined} />
        </div>
        <div className="hsearch-field">
          <label htmlFor="hsearch-date" className="hsearch-label">Travel date</label>
          <TextInput id="hsearch-date" size="lg" type="date" value={date} min={today} max={last}
            onChange={(e) => setDate(e.currentTarget.value || today)} leftSection={<IconCalendar size={22} />} className="hsearch-input"
            description={dateInWords} inputWrapperOrder={['label', 'input', 'description', 'error']} />
        </div>
        <Button type="submit" color="teal" size="xl" className="hsearch-go" leftSection={<IconSearch size={24} />}>Find my bus</Button>
      </div>
    </form>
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
