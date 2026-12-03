import { Button, Text, Title } from '@mantine/core'
import { IconArrowRight, IconCircleCheckFilled, IconPhone } from '@tabler/icons-react'
import { Link } from 'react-router'
import coachHighway from '../assets/photos/coach-highway.jpg'
import driver from '../assets/photos/driver.jpg'
import { company } from '../brand/company'
import { PublicPage } from '../components/PublicPage'
import { IconLock, IconMessage, IconRoute, IconShield } from './LandingPage'

/**
 * About TransitHub. Only statements the company can stand behind: mission,
 * what we do and what we stand for. Company history, leadership and figures
 * are added when the business supplies them. Says what we do, never how it
 * works inside (see the decision log, 2 Dec 2026).
 */
const principles = [
  { icon: <IconShield />, title: 'Approved companies only',
    text: 'Every bus company is approved by our team before it can sell tickets, so you know who you’re travelling with.' },
  { icon: <IconRoute />, title: 'Made for Zambia',
    text: 'Built around how people here travel and pay: intercity buses, booking offices and mobile money.' },
  { icon: <IconLock />, title: 'Your details stay private',
    text: 'We keep your personal details safe, in line with Zambia’s Data Protection Act.' },
  { icon: <IconMessage />, title: 'Clear and fair',
    text: 'We explain our decisions plainly, and our team is always here to answer your questions.' },
]

const whatWeDo = [
  {
    image: driver, alt: 'A smiling bus driver at the wheel', eyebrow: 'For passengers', title: 'Travel with confidence',
    text: 'Find a bus from an approved company, choose your seat and pay with mobile money. Your ticket arrives straight away.',
    points: ['Only approved bus companies', 'Book online, any time of day', 'Your ticket instantly, by SMS'],
    action: { label: 'Find a bus', to: '/find-a-bus' },
  },
  {
    image: coachHighway, alt: 'A bus on an open road', eyebrow: 'For bus companies', title: 'Grow your business',
    text: 'Simple tools to sell more tickets and run your business, from your buses and staff to your trips and daily sales.',
    points: ['Sell online and at your booking offices', 'Accept mobile money', 'Everything in one simple dashboard'],
    action: { label: 'Register your company', to: '/register' },
  },
]

export function AboutPage() {
  return (
    <PublicPage eyebrow="About us" title="About TransitHub"
      lead="TransitHub brings Zambia’s bus travel together in one place: an easy, trusted way for passengers to travel, and simple tools for bus companies to run their business."
      aside={<MissionStatement />}>

      <section className="lp-section" aria-labelledby="what-title">
        <div className="lp-heading is-split">
          <div>
            <span className="lp-eyebrow">What we do</span>
            <Title order={2} id="what-title" className="lp-heading-title">Two sides of every journey</Title>
          </div>
          <Text className="lp-heading-lead">We serve the people who travel and the companies that carry them.</Text>
        </div>
        <div className="about-sides">
          {whatWeDo.map((side) => (
            <article key={side.title} className="about-side">
              <div className="about-side-photo"><img src={side.image} alt={side.alt} width={612} height={300} loading="lazy" /></div>
              <div className="about-side-body">
                <span className="lp-eyebrow">{side.eyebrow}</span>
                <Title order={3} className="lp-feature-title about-side-title">{side.title}</Title>
                <Text className="lp-card-text">{side.text}</Text>
                <ul className="lp-checks">
                  {side.points.map((p) => <li key={p}><IconCircleCheckFilled size={20} aria-hidden />{p}</li>)}
                </ul>
                <Link to={side.action.to} className="lp-hero-link about-side-link">{side.action.label}<IconArrowRight size={16} aria-hidden /></Link>
              </div>
            </article>
          ))}
        </div>
      </section>

      <section className="lp-section" aria-labelledby="principles-title">
        <div className="lp-heading is-center">
          <span className="lp-eyebrow">Our principles</span>
          <Title order={2} id="principles-title" className="lp-heading-title">What we stand for</Title>
        </div>
        <div className="lp-trust about-principles">
          {principles.map((p) => (
            <article key={p.title} className="lp-trust-item">
              <span className="lp-icon lp-icon-lg" aria-hidden>{p.icon}</span>
              <Text className="lp-card-title">{p.title}</Text>
              <Text className="lp-card-text">{p.text}</Text>
            </article>
          ))}
        </div>
      </section>

      <section className="lp-cta" aria-labelledby="about-cta-title">
        <div className="lp-cta-inner">
          <span className="lp-eyebrow">For bus companies</span>
          <Title order={2} id="about-cta-title" className="lp-cta-title">Run a bus <span className="lp-gradient-text">company?</span></Title>
          <Text className="lp-cta-lead">Join TransitHub and give your passengers an easy, trusted way to book with you.</Text>
          <div className="lp-actions lp-actions-center">
            <Button size="lg" color="teal" component={Link} to="/register" rightSection={<IconArrowRight size={18} />}>Register your company</Button>
            <Button size="lg" variant="default" component={Link} to="/contact">Talk to our team</Button>
          </div>
          {company.phone && (
            <Text className="lp-cta-phone">
              <IconPhone size={15} aria-hidden /> Prefer to talk? Call <a href={`tel:${company.phone.replace(/\s/g, '')}`}>{company.phone}</a>
            </Text>
          )}
        </div>
      </section>
    </PublicPage>
  )
}

/** The mission, shown as a highlighted statement in the page header. */
function MissionStatement() {
  return (
    <figure className="about-mission">
      <span className="about-mission-mark" aria-hidden>“</span>
      <span className="lp-eyebrow">Our mission</span>
      <blockquote className="about-mission-text">To make bus travel in Zambia safer, simpler and more reliable.</blockquote>
    </figure>
  )
}
