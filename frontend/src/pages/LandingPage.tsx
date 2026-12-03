import type { ReactNode } from 'react'
import { Button, Text, Title } from '@mantine/core'
import {
  IconArrowRight, IconCertificate as TablerCertificate, IconCircleCheckFilled, IconId as TablerId, IconLicense as TablerLicense,
  IconPhone, IconReceiptTax as TablerReceiptTax,
} from '@tabler/icons-react'
import { Link, useNavigate } from 'react-router'
import coachCity from '../assets/photos/coach-city.jpg'
import coachHighway from '../assets/photos/coach-highway.jpg'
import driver from '../assets/photos/driver.jpg'
import { company } from '../brand/company'
import { zambiaToday } from '../lib/ticketing'
import { SearchForm } from './FindBusPage'
import { SiteFooter } from '../components/SiteFooter'

/**
 * The public home page, written for customers, not for the team that builds
 * TransitHub: passengers first, then bus companies. It speaks in
 * benefits, never in system mechanics, and says plainly what is available
 * today and what is still to come.
 */
export function LandingPage() {
  return (
    <div className="landing lp">
      <Hero />
      <ForPassengers />
      <ForCompanies />
      <Joining />
      <Trust />
      <ClosingCta />
      <SiteFooter />
    </div>
  )
}

/* ------------------------------------------------------------------ */
/* Hero                                                                 */
/* ------------------------------------------------------------------ */

function Hero() {
  const navigate = useNavigate()
  return (
    <section className="lp-hero" aria-labelledby="hero-title">
      <div className="lp-hero-bg" aria-hidden />
      <div className="lp-hero-grid">
        <div className="lp-hero-copy">
          <span className="lp-pill"><span className="lp-pill-dot" aria-hidden />Book online · Pay with mobile money</span>
          <Title order={1} id="hero-title" className="lp-hero-title">
            Bus travel in Zambia, <span className="lp-gradient-text">made simple.</span>
          </Title>
          <Text className="lp-hero-lead">
            Find your bus, book your seat and pay with mobile money, all with bus companies approved by TransitHub.
          </Text>
          <p className="lp-hero-aside">
            Run a bus company?{' '}
            <a href="#companies" className="lp-hero-link">
              See how TransitHub helps you sell more seats<IconArrowRight size={16} aria-hidden />
            </a>
          </p>
        </div>

        <div className="lp-hero-visual">
          <img src={coachCity} alt="A modern intercity bus ready for boarding" className="lp-hero-photo" width={640} height={427} />
          <TicketPreview />
        </div>
      </div>

      <div className="lp-hero-search">
        <SearchForm inline initial={{ from: '', to: '', date: zambiaToday() }}
          onSearch={(q) => navigate(`/find-a-bus?${new URLSearchParams(q)}`)} />
      </div>

      <ul className="lp-hero-points" aria-label="Why travel with TransitHub">
        {heroPoints.map((p) => (
          <li key={p}><IconCircleCheckFilled size={16} aria-hidden />{p}</li>
        ))}
      </ul>
    </section>
  )
}

const heroPoints = [
  'Only approved bus companies',
  'Pay with MTN MoMo, Airtel Money or Zamtel Money',
  'Your ticket instantly, by SMS or email',
]

/**
 * An example of the ticket a passenger receives, so visitors can see what they get.
 * Illustrative only, and labelled as an example. It floats gently over the photo.
 */
function TicketPreview() {
  return (
    <figure className="hero-ticket lp-ticket" aria-label="Example of a TransitHub ticket">
      <div className="hero-ticket-head">
        <span className="hero-ticket-kicker">Example ticket</span>
        <span className="hero-ticket-status">✓ Paid</span>
      </div>
      <div className="hero-ticket-route">
        <span><span className="hero-ticket-label">From</span><b>Lusaka</b></span>
        <span className="hero-ticket-line" aria-hidden />
        <span className="hero-ticket-to"><span className="hero-ticket-label">To</span><b>Livingstone</b></span>
      </div>
      <div className="hero-ticket-meta">
        <span><span className="hero-ticket-label">Departs</span>06:00</span>
        <span><span className="hero-ticket-label">Seat</span>14A</span>
        <span><span className="hero-ticket-label">Paid with</span>MTN MoMo</span>
      </div>
    </figure>
  )
}

/* ------------------------------------------------------------------ */
/* Passengers                                                           */
/* ------------------------------------------------------------------ */

const journey = [
  { icon: <IconSearch />, title: 'Find your bus', text: 'Search by town and date, and compare departure times, prices and free seats across bus companies.' },
  { icon: <IconSeat />, title: 'Choose your seat', text: 'Pick your seat on the bus layout. No account needed: just your name and phone number.' },
  { icon: <IconWallet />, title: 'Pay with mobile money', text: 'Pay securely with MTN MoMo, Airtel Money or Zamtel Money. Your seat is held for you while you pay.' },
  { icon: <IconTicket />, title: 'Get your ticket', text: 'Your ticket arrives the moment you pay: on your phone, by SMS or email, or printed at the office.' },
]

function ForPassengers() {
  return (
    <section className="lp-section" id="passengers" aria-labelledby="passengers-title">
      <SectionHeading eyebrow="For passengers" id="passengers-title" title="Your journey, made easy"
        lead="Booking a bus seat should be as easy as sending money. Here is how it works." />

      <ol className="lp-journey">
        {journey.map((step, i) => (
          <li key={step.title} className="lp-journey-step">
            <div className="lp-journey-top">
              <span className="lp-icon lp-icon-lg" aria-hidden>{step.icon}</span>
              <span className="lp-journey-num">{String(i + 1).padStart(2, '0')}</span>
            </div>
            <Text className="lp-card-title">{step.title}</Text>
            <Text className="lp-card-text">{step.text}</Text>
          </li>
        ))}
      </ol>

      <div className="lp-feature">
        <img src={driver} alt="A smiling bus driver at the wheel" className="lp-feature-photo" width={480} height={320} loading="lazy" />
        <div className="lp-feature-body">
          <span className="lp-verified lp-feature-badge"><IconCircleCheckFilled size={16} aria-hidden />Approved companies only</span>
          <Title order={3} className="lp-feature-title">Travel with bus companies you can trust</Title>
          <Text className="lp-card-text lp-feature-text">
            Every bus company on TransitHub is approved by our team before it can sell tickets, so you always know who
            you’re travelling with. Don’t see your route yet? More bus companies are joining soon.
          </Text>
          <div className="lp-actions lp-feature-actions">
            <Button size="lg" color="teal" component={Link} to="/find-a-bus" rightSection={<IconArrowRight size={18} />}>
              Find a bus
            </Button>
            <Text className="lp-feature-aside">
              Run a bus company? <Link to="/register" className="lp-hero-link">Join TransitHub<IconArrowRight size={15} aria-hidden /></Link>
            </Text>
          </div>
        </div>
      </div>
    </section>
  )
}

/* ------------------------------------------------------------------ */
/* Bus companies: photo on one side, benefits on the other            */
/* ------------------------------------------------------------------ */

const companyBenefits: { icon: ReactNode; title: string; text: string }[] = [
  { icon: <IconRoute />, title: 'Sell more seats', text: 'Reach passengers online and at your booking offices.' },
  { icon: <IconTicket />, title: 'No double bookings', text: 'Every seat is sold only once, wherever it is sold.' },
  { icon: <IconWallet />, title: 'Accept mobile money', text: 'Passengers pay with MTN MoMo, Airtel Money or Zamtel Money.' },
  { icon: <IconBuilding />, title: 'Run your business in one place', text: 'Your buses, staff, trips and daily sales in one simple dashboard.' },
  { icon: <IconShield />, title: 'Win passengers’ trust', text: 'Only approved bus companies can sell on TransitHub.' },
]

function ForCompanies() {
  return (
    <section className="lp-section" id="companies" aria-labelledby="companies-title">
      <div className="lp-split">
        <div className="lp-split-media">
          <img src={coachHighway} alt="A bus on an open road" width={612} height={459} loading="lazy" />
        </div>
        <div className="lp-split-body">
          <span className="lp-eyebrow">For bus companies</span>
          <Title order={2} id="companies-title" className="lp-heading-title">Grow your business with TransitHub</Title>
          <Text className="lp-heading-lead">
            Whether you run one bus or a national fleet, TransitHub helps you fill more seats and spend less time on paperwork.
          </Text>
          <ul className="lp-benefits">
            {companyBenefits.map((b) => (
              <li key={b.title}>
                <span className="lp-icon" aria-hidden>{b.icon}</span>
                <span><b>{b.title}</b><span>{b.text}</span></span>
              </li>
            ))}
          </ul>
          <div className="lp-actions">
            <Button size="md" color="teal" component={Link} to="/register" rightSection={<IconArrowRight size={18} />}>Register your company</Button>
            <Button size="md" variant="default" component={Link} to="/services/companies">See all services</Button>
          </div>
        </div>
      </div>
    </section>
  )
}

/* ------------------------------------------------------------------ */
/* How to join: every step visible at once, then what to have ready    */
/* ------------------------------------------------------------------ */

const joinSteps: { title: string; text: string; when: string }[] = [
  { title: 'Apply online',
    text: 'Create your account, tell us about your company and upload your documents.', when: 'Usually in one sitting' },
  { title: 'We review your application',
    text: 'Our team looks over your details. If anything is missing, we tell you exactly what we need.', when: 'We keep you updated by email' },
  { title: 'Get our decision',
    text: 'We let you know the outcome. If we can’t approve you yet, we explain why, and you can appeal within 30 days.', when: 'Sent to you by email' },
  { title: 'Start selling',
    text: 'You receive your TransitHub company code. Add your buses, routes and staff, and start selling tickets.', when: 'Straight after approval' },
]

const joinDocuments: { icon: ReactNode; title: string; from: string }[] = [
  { icon: <TablerCertificate size={24} stroke={1.6} />, title: 'Certificate of Incorporation', from: 'From PACRA' },
  { icon: <TablerLicense size={24} stroke={1.6} />, title: 'Road Service Licence', from: 'From RTSA' },
  { icon: <TablerId size={24} stroke={1.6} />, title: 'NRC or passport', from: 'For each director who will sign' },
  { icon: <TablerReceiptTax size={24} stroke={1.6} />, title: 'ZRA tax clearance', from: 'If you have one' },
]

function Joining() {
  return (
    <section className="lp-section" aria-labelledby="join-title" id="join">
      <SectionHeading center eyebrow="How to join" id="join-title" title="Join TransitHub in four simple steps"
        lead="From your application to your first ticket sale. Here is what happens, and what you need to have ready." />

      <ol className="lp-steps">
        {joinSteps.map((s, i) => (
          <li key={s.title} className="lp-step">
            <div className="lp-step-top">
              <span className="lp-step-num" aria-hidden>{i + 1}</span>
              <span className="lp-step-line" aria-hidden />
            </div>
            <Text className="lp-card-title"><span className="visually-hidden">Step {i + 1}: </span>{s.title}</Text>
            <Text className="lp-card-text">{s.text}</Text>
            <span className="lp-step-when">{s.when}</span>
          </li>
        ))}
      </ol>

      <div className="lp-ready">
        <div className="lp-ready-head">
          <Title order={3} className="lp-ready-title">What you’ll need to apply</Title>
          <Text className="lp-card-text">A clear photo or scan of each document is fine.</Text>
        </div>
        <ul className="lp-ready-list">
          {joinDocuments.map((d) => (
            <li key={d.title}>
              <span className="lp-ready-icon" aria-hidden>{d.icon}</span>
              <b>{d.title}</b>
              <span>{d.from}</span>
            </li>
          ))}
        </ul>
        <div className="lp-actions lp-actions-center lp-ready-actions">
          <Button size="lg" color="teal" component={Link} to="/register" rightSection={<IconArrowRight size={18} />}>Start your registration</Button>
          <Button size="lg" variant="default" component={Link} to="/contact">Talk to our team</Button>
        </div>
      </div>
    </section>
  )
}

/* ------------------------------------------------------------------ */
/* Trust and the closing call to action                                 */
/* ------------------------------------------------------------------ */

function Trust() {
  const promises = [
    { icon: <IconShield />, title: 'Approved companies only',
      text: 'Every bus company is approved by our team before it can sell tickets, so you always know who you’re travelling with.' },
    { icon: <IconLock />, title: 'Your details stay private',
      text: 'We keep your personal details safe and use them only to serve you, in line with Zambia’s Data Protection Act.' },
    { icon: <IconMessage />, title: 'Help when you need it',
      text: 'Our team is here to help by phone or message, before and after you travel.' },
  ]
  return (
    <section className="lp-section" aria-labelledby="trust-title">
      <SectionHeading center eyebrow="Our promise" id="trust-title" title="Built on trust"
        lead="Whether you are travelling or running a bus company, this is what you can count on." />
      <div className="lp-trust">
        {promises.map((p) => (
          <article key={p.title} className="lp-trust-item">
            <span className="lp-icon lp-icon-lg" aria-hidden>{p.icon}</span>
            <Text className="lp-card-title">{p.title}</Text>
            <Text className="lp-card-text">{p.text}</Text>
          </article>
        ))}
      </div>
    </section>
  )
}

/** The final call to action for bus companies, with reassurance and a direct line. */
function ClosingCta() {
  return (
    <section className="lp-cta" aria-labelledby="closing-title">
      <div className="lp-cta-inner">
        <span className="lp-eyebrow">For bus companies</span>
        <Title order={2} id="closing-title" className="lp-cta-title">Fill more seats with <span className="lp-gradient-text">TransitHub</span></Title>
        <Text className="lp-cta-lead">
          Sell tickets at your booking offices and online, and see every sale as it happens. Getting started is simple.
        </Text>
        <div className="lp-actions lp-actions-center">
          <Button size="lg" color="teal" component={Link} to="/register" rightSection={<IconArrowRight size={18} />}>Register your company</Button>
          <Button size="lg" variant="default" component={Link} to="/contact">Talk to our team first</Button>
        </div>
        {company.phone && (
          <Text className="lp-cta-phone">
            <IconPhone size={15} aria-hidden /> Or call <a href={`tel:${company.phone.replace(/\s/g, '')}`}>{company.phone}</a>
          </Text>
        )}
      </div>
    </section>
  )
}

/* ------------------------------------------------------------------ */

function SectionHeading({ eyebrow, title, lead, id, center }: { eyebrow: string; title: string; lead: string; id: string; center?: boolean }) {
  return (
    // Centred headings stack; the others split: title on the left, description on the right.
    <div className={`lp-heading ${center ? 'is-center' : 'is-split'}`}>
      <div>
        <span className="lp-eyebrow">{eyebrow}</span>
        <Title order={2} id={id} className="lp-heading-title">{title}</Title>
      </div>
      <Text className="lp-heading-lead">{lead}</Text>
    </div>
  )
}

const svg = { width: 20, height: 20, viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', strokeWidth: 1.8, strokeLinecap: 'round' as const, strokeLinejoin: 'round' as const }
export function IconBuilding(): ReactNode { return <svg {...svg}><path d="M4 21V5a1 1 0 0 1 1-1h9a1 1 0 0 1 1 1v16M15 9h4a1 1 0 0 1 1 1v11M3 21h18M8 8h3M8 12h3M8 16h3" /></svg> }
export function IconRoute(): ReactNode { return <svg {...svg}><circle cx="6" cy="19" r="2" /><circle cx="18" cy="5" r="2" /><path d="M8 19h8.5a3.5 3.5 0 0 0 0-7h-9a3.5 3.5 0 0 1 0-7H16" /></svg> }
export function IconTicket(): ReactNode { return <svg {...svg}><path d="M3 8a2 2 0 0 0 2-2h14a2 2 0 0 0 2 2v2a2 2 0 0 0 0 4v2a2 2 0 0 0-2 2H5a2 2 0 0 0-2-2v-2a2 2 0 0 0 0-4z" /><path d="M13 6v12" strokeDasharray="2 2" /></svg> }
export function IconSearch(): ReactNode { return <svg {...svg}><circle cx="11" cy="11" r="7" /><path d="M20 20l-3.5-3.5" /></svg> }
export function IconSeat(): ReactNode { return <svg {...svg}><path d="M7 4a2 2 0 0 1 2 2v7h7l2 7M5 13h4M10 13v7M6 20h8" /></svg> }
export function IconWallet(): ReactNode { return <svg {...svg}><path d="M4 7a2 2 0 0 1 2-2h11v2" /><rect x="3" y="7" width="18" height="13" rx="2" /><path d="M16 13.5h2" /></svg> }
export function IconChart(): ReactNode { return <svg {...svg}><path d="M4 20V10M10 20V4M16 20v-7M22 20H2" /></svg> }
export function IconShield(): ReactNode { return <svg {...svg}><path d="M12 3l8 3v6c0 4.5-3.4 8.3-8 9-4.6-.7-8-4.5-8-9V6z" /><path d="M9 12l2 2 4-4" /></svg> }
export function IconLock(): ReactNode { return <svg {...svg}><rect x="4" y="11" width="16" height="10" rx="2" /><path d="M8 11V7a4 4 0 0 1 8 0v4M12 15v2" /></svg> }
export function IconScale(): ReactNode { return <svg {...svg}><path d="M12 3v18M7 21h10M5 7h14M5 7l-3 7a3 3 0 0 0 6 0zM19 7l-3 7a3 3 0 0 0 6 0z" /></svg> }
export function IconDocument(): ReactNode { return <svg {...svg}><path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z" /><path d="M14 3v5h5M9 13h6M9 17h4" /></svg> }
export function IconMessage(): ReactNode { return <svg {...svg}><path d="M21 12a8 8 0 0 1-11.6 7.1L4 20l1-4.6A8 8 0 1 1 21 12z" /><path d="M8.5 12h7M8.5 9h5" /></svg> }
export function IconKey(): ReactNode { return <svg {...svg}><circle cx="8" cy="15" r="4" /><path d="M10.8 12.2L20 3M16 7l3 3M14 9l2 2" /></svg> }
