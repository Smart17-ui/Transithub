import type { ReactNode } from 'react'
import { Badge, Button, Group, Paper, Text, Title } from '@mantine/core'
import { Link, Navigate, NavLink, useLocation, useParams } from 'react-router'
import { IconArrowRight, IconBus, IconUsers } from '@tabler/icons-react'
import { PublicPage } from '../components/PublicPage'
import { IconBuilding, IconChart, IconRoute, IconShield, IconTicket, IconWallet } from './LandingPage'

type Service = { name: string; text: string; available: boolean; icon: ReactNode }

const companyServices: Service[] = [
  { name: 'Company registration', available: true, icon: <IconShield />,
    text: 'Apply to join TransitHub. Our team checks your company and licence, and once you are approved you receive your own TransitHub company code.' },
  { name: 'Routes, timetables and trips', available: true, icon: <IconRoute />,
    text: 'Set up your stops, routes and buses, plan your timetable and fares, and assign a driver and a bus to every trip.' },
  { name: 'Counter ticket sales', available: true, icon: <IconTicket />,
    text: 'Sell tickets at your booking offices from a live seat map, with cash-ups at the end of every shift.' },
  { name: 'Online sales', available: true, icon: <IconWallet />,
    text: 'Passengers find your buses, choose their seats and pay with MTN MoMo, Airtel Money or Zamtel Money.' },
  { name: 'Your staff', available: true, icon: <IconBuilding />,
    text: 'Invite your ticket agents, supervisors and conductors, each with access to just what their job needs.' },
  { name: 'Business reports', available: true, icon: <IconChart />,
    text: 'See sales by route, office and channel, and how much you are earning.' },
  { name: 'Bus maintenance records', available: false, icon: <IconRoute />,
    text: 'Keep track of every bus’s inspections and when it is due for servicing.' },
  { name: 'Luggage and parcels', available: false, icon: <IconTicket />,
    text: 'Accept and track luggage and parcels from drop-off to collection.' },
]

const travellerServices: Service[] = [
  { name: 'Find your journey', available: true, icon: <IconRoute />,
    text: 'Compare departure times, prices and available seats across bus companies in one place.' },
  { name: 'Book without an account', available: true, icon: <IconTicket />,
    text: 'Choose your seats and book with just your name and mobile number. No account needed.' },
  { name: 'Pay with mobile money', available: true, icon: <IconWallet />,
    text: 'Pay with MTN MoMo, Airtel Money or Zamtel Money. Your ticket is issued as soon as your payment goes through.' },
  { name: 'Your ticket on your phone', available: true, icon: <IconTicket />,
    text: 'We send your tickets by SMS the moment you pay. Show them on your phone when you board.' },
  { name: 'Change your plans', available: true, icon: <IconShield />,
    text: 'Correct a name or cancel a ticket using your booking reference and a code we send to your phone.' },
  { name: 'Your passenger account', available: false, icon: <IconBuilding />,
    text: 'Sign in with your phone number for faster booking and all your trips in one place.' },
  { name: 'Send a parcel', available: false, icon: <IconTicket />,
    text: 'Send parcels with trusted bus companies and follow them all the way to collection.' },
]

const audiences = {
  travellers: {
    title: 'Travel by bus, made simple',
    lead: 'Find your bus, choose your seat and pay with mobile money, all from your phone.',
    services: travellerServices,
    actions: <>
      <Button size="lg" color="teal" component={Link} to="/find-a-bus" rightSection={<IconArrowRight size={18} />}>Find a bus</Button>
      <Button size="lg" variant="default" component={Link} to="/support">Help and support</Button>
    </>,
  },
  companies: {
    title: 'Run your bus company from one place',
    lead: 'Fill more seats, sell at the counter and online, and see how your business is doing.',
    services: companyServices,
    actions: <>
      <Button size="lg" color="teal" component={Link} to="/register" rightSection={<IconArrowRight size={18} />}>Register your company</Button>
      <Button size="lg" variant="default" component={Link} to="/contact">Talk to our team</Button>
    </>,
  },
}

export function ServicesPage() {
  const { audience } = useParams()
  const { hash } = useLocation()
  // Older links pointed at sections of one page (/services#operators).
  if (audience !== 'travellers' && audience !== 'companies') {
    return <Navigate to={hash === '#operators' ? '/services/companies' : '/services/travellers'} replace />
  }
  const page = audiences[audience]
  const available = page.services.filter((s) => s.available)
  const soon = page.services.filter((s) => !s.available)
  return (
    <PublicPage eyebrow="Services" title={page.title} lead={page.lead}>
      <section className="landing-section" aria-label="Services">
        <nav className="audience-switch" aria-label="Who the services are for">
          <NavLink to="/services/travellers" className="audience-tab" state={{ keepScroll: true }} preventScrollReset>
            <span className="audience-tab-icon"><IconUsers size={20} /></span>
            <span><b>For travellers</b><small>Booking, tickets and changes</small></span>
          </NavLink>
          <NavLink to="/services/companies" className="audience-tab" state={{ keepScroll: true }} preventScrollReset>
            <span className="audience-tab-icon"><IconBus size={20} /></span>
            <span><b>For bus companies</b><small>Sales, trips and reports</small></span>
          </NavLink>
        </nav>

        <ServiceGroup title="Available now" services={available} />
        {soon.length > 0 && <ServiceGroup title="Coming soon" services={soon} soon />}

      </section>

      {/* The same light, centred closing section as the home page. */}
      <section className="lp-cta" aria-labelledby="services-next-title">
        <div className="lp-cta-inner">
          <span className="lp-eyebrow">{audience === 'travellers' ? 'For travellers' : 'For bus companies'}</span>
          <Title order={2} id="services-next-title" className="lp-cta-title">
            {audience === 'travellers'
              ? <>Ready to <span className="lp-gradient-text">travel?</span></>
              : <>Ready to bring your buses <span className="lp-gradient-text">online?</span></>}
          </Title>
          <Text className="lp-cta-lead">
            {audience === 'travellers'
              ? 'Find your bus and book your seat in a few minutes. No account needed, and you pay with mobile money.'
              : 'Apply online in a few minutes, or talk to our team first. We check your documents and let you know the outcome.'}
          </Text>
          <div className="lp-actions lp-actions-center">{page.actions}</div>
        </div>
      </section>
    </PublicPage>
  )
}

function ServiceGroup({ title, services, soon = false }: { title: string; services: Service[]; soon?: boolean }) {
  return (
    <div className="service-group">
      <div className="service-group-head">
        <span className={`lp-pill ${soon ? 'lp-pill-amber' : ''}`}><span className="lp-pill-dot" aria-hidden />{title}</span>
        <span className="service-group-count">{services.length} {services.length === 1 ? 'service' : 'services'}</span>
      </div>
      <div className="service-grid">
        {services.map((service) => (
          <Paper key={service.name} className={`service-card ${service.available ? 'is-available' : 'is-soon'}`} radius="lg" p="lg">
            <Group justify="space-between" align="flex-start" wrap="nowrap">
              <span className="module-icon" aria-hidden>{service.icon}</span>
              {!service.available && <Badge size="sm" radius="xl" variant="light" color="gray">Coming soon</Badge>}
            </Group>
            <Text fw={700} mt="md">{service.name}</Text>
            <Text size="sm" c="dimmed" mt={6}>{service.text}</Text>
          </Paper>
        ))}
      </div>
    </div>
  )
}
