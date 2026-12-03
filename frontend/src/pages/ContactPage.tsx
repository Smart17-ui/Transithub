import { useState, type FormEvent, type ReactNode } from 'react'
import { Alert, Button, Checkbox, Paper, SimpleGrid, Text, TextInput, Textarea, Title } from '@mantine/core'
import { IconArrowRight } from '@tabler/icons-react'
import { Link } from 'react-router'
import { useMutation } from '@tanstack/react-query'
import { api } from '../api/client'
import type { EnquiryTopic, NewEnquiry } from '../api/types'
import { company } from '../brand/company'
import { ApiError } from '../components/common'
import { PublicPage } from '../components/PublicPage'
import { IconBuilding, IconMessage, IconSearch, IconShield, IconTicket } from './LandingPage'

const topics: Array<{ value: EnquiryTopic; label: string; hint: string; icon: ReactNode }> = [
  { value: 'COMPANY_REGISTRATION', label: 'I run a bus company', hint: 'Joining TransitHub or my application', icon: <IconBuilding /> },
  { value: 'TRAVEL', label: 'I’m travelling', hint: 'Journeys, bookings and tickets', icon: <IconTicket /> },
  { value: 'PARTNERSHIP', label: 'Partnerships or media', hint: 'Working with TransitHub', icon: <IconShield /> },
  { value: 'OTHER', label: 'Something else', hint: 'Any other question', icon: <IconMessage /> },
]

const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/
const PHONE = /^\+?[0-9 -]{7,20}$/

const empty: NewEnquiry = {
  topic: 'COMPANY_REGISTRATION', fullName: '', email: '', phone: '', companyName: '', message: '',
  consentGiven: false, website: '',
}

export function ContactPage() {
  return (
    <PublicPage eyebrow="Contact" title="We’d love to hear from you"
      lead="Whether you run a bus company, are planning a journey or would like to work with us, send us a message and our team will get back to you."
      intro={<QuickContact />}>
      <section className="landing-section" id="message" aria-label="Contact TransitHub">
        <div className="contact-layout">
          <ContactForm />
          <ContactAside />
        </div>
      </section>
    </PublicPage>
  )
}

function ContactForm() {
  const [form, setForm] = useState<NewEnquiry>(empty)
  const [touched, setTouched] = useState(false)
  const set = <K extends keyof NewEnquiry>(key: K, value: NewEnquiry[K]) => setForm((f) => ({ ...f, [key]: value }))
  const send = useMutation({
    mutationFn: () => api.submitEnquiry({
      ...form, fullName: form.fullName.trim(), email: form.email.trim(), message: form.message.trim(),
      phone: form.phone?.trim() || null, companyName: form.companyName?.trim() || null,
    }),
  })

  const errors = {
    fullName: !form.fullName.trim() ? 'Please enter your name' : null,
    email: !form.email.trim() ? 'Please enter your email address'
      : !EMAIL.test(form.email.trim()) ? 'Please enter a valid email address' : null,
    phone: form.phone?.trim() && !PHONE.test(form.phone.trim()) ? 'Please enter a valid phone number, for example +260 977 123 456' : null,
    message: form.message.trim().length < 10 ? 'Please tell us a little more (at least 10 characters)' : null,
    consent: !form.consentGiven ? 'Please confirm so that we can reply to you' : null,
  }
  const valid = Object.values(errors).every((e) => !e)
  const show = (error: string | null) => (touched ? error : null)

  function submit(event: FormEvent) {
    event.preventDefault()
    setTouched(true)
    if (valid) send.mutate()
  }

  if (send.isSuccess) {
    const firstName = form.fullName.trim().split(/\s+/)[0]
    return (
      <Paper className="service-card contact-form" radius="xl" p="xl">
        <span className="success-mark" aria-hidden>✓</span>
        <Title order={2} className="contact-success-title">Thank you, {firstName}.</Title>
        <Text c="dimmed" mt="sm">
          Your message has been received. We will reply to <b>{form.email.trim()}</b> as soon as possible.
        </Text>
        {send.data.reference && (
          <Text mt="md">Your reference number is <b>{send.data.reference}</b>. Please quote it if you contact us again.</Text>
        )}
        <Button variant="default" radius="xl" mt="xl" onClick={() => { setForm(empty); setTouched(false); send.reset() }}>
          Send another message
        </Button>
      </Paper>
    )
  }

  const asksForCompany = form.topic === 'COMPANY_REGISTRATION' || form.topic === 'PARTNERSHIP'
  return (
    <Paper component="form" className="service-card contact-form" radius="xl" p="xl" onSubmit={submit} noValidate>
      <Title order={2} className="contact-form-title">Send us a message</Title>
      <Text size="sm" c="dimmed" mt={4}>Fields marked with * are required.</Text>

      <fieldset className="contact-topics">
        <legend className="contact-topics-legend">How can we help?</legend>
        <div className="contact-topic-grid" role="radiogroup" aria-label="How can we help?">
          {topics.map((t) => (
            <button key={t.value} type="button" role="radio" aria-checked={form.topic === t.value}
              className={`contact-topic ${form.topic === t.value ? 'is-on' : ''}`} onClick={() => set('topic', t.value)}>
              <span className="lp-icon" aria-hidden>{t.icon}</span>
              <span><b>{t.label}</b><span>{t.hint}</span></span>
            </button>
          ))}
        </div>
      </fieldset>
      <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="md" mt="lg">
        <TextInput size="md" label="Full name" autoComplete="name" required value={form.fullName} error={show(errors.fullName)}
          onChange={(e) => set('fullName', e.currentTarget.value)} maxLength={200} />
        <TextInput size="md" label="Email address" type="email" autoComplete="email" required value={form.email} error={show(errors.email)}
          onChange={(e) => set('email', e.currentTarget.value)} maxLength={254} />
        <TextInput size="md" label="Phone number" type="tel" autoComplete="tel" placeholder="Optional" value={form.phone ?? ''}
          error={show(errors.phone)} onChange={(e) => set('phone', e.currentTarget.value)} />
        {asksForCompany && (
          <TextInput size="md" label="Company name" autoComplete="organization" placeholder="Optional" value={form.companyName ?? ''}
            onChange={(e) => set('companyName', e.currentTarget.value)} maxLength={200} />
        )}
      </SimpleGrid>
      <Textarea size="md" label="Your message" required mt="md" autosize minRows={5} maxLength={4000}
        placeholder={form.topic === 'COMPANY_REGISTRATION'
          ? 'Tell us about your company, for example your routes and the number of buses you run.'
          : 'How can we help you?'}
        value={form.message} error={show(errors.message)} onChange={(e) => set('message', e.currentTarget.value)} />

      {/* Hidden from people; automated spam fills it in. */}
      <div className="hp-field" aria-hidden="true">
        <label>Leave this field empty<input tabIndex={-1} autoComplete="off" value={form.website}
          onChange={(e) => set('website', e.currentTarget.value)} /></label>
      </div>

      <Checkbox mt="md" checked={form.consentGiven} error={show(errors.consent)}
        onChange={(e) => set('consentGiven', e.currentTarget.checked)}
        label="I agree that TransitHub may use these details to reply to my message, in line with the Data Protection Act, 2021." />

      {send.error && <ApiError error={send.error} />}
      <Button type="submit" size="lg" color="teal" mt="lg" fullWidth loading={send.isPending} rightSection={<IconArrowRight size={18} />}>
        Send message
      </Button>
    </Paper>
  )
}

const quickAnswers = [
  { icon: <IconTicket />, title: 'Change or cancel a booking', text: 'Correct a name or cancel a ticket yourself.', to: '/manage-booking' },
  { icon: <IconMessage />, title: 'Common questions', text: 'Payments, tickets, refunds and more.', to: '/support' },
  { icon: <IconBuilding />, title: 'Register your bus company', text: 'Apply online in a few minutes.', to: '/register' },
  { icon: <IconSearch />, title: 'Find a bus', text: 'Search buses by town and date.', to: '/find-a-bus' },
]

/** Answers people can find themselves, without waiting for a reply. */
function ContactAside() {
  const hasDetails = company.phone || company.email || company.address
  return (
    <aside className="contact-quick" aria-labelledby="quick-title">
      <Title order={2} id="quick-title" className="contact-quick-title">Looking for a quick answer?</Title>
      <Text className="lp-card-text">You may not need to wait for a reply.</Text>
      <ul className="contact-quick-list">
        {quickAnswers.map((q) => (
          <li key={q.title}>
            <Link to={q.to} className="contact-quick-link">
              <span className="lp-icon" aria-hidden>{q.icon}</span>
              <span><b>{q.title}</b><span>{q.text}</span></span>
              <IconArrowRight size={18} className="contact-quick-arrow" aria-hidden />
            </Link>
          </li>
        ))}
      </ul>
      {!hasDetails && (
        <Alert variant="light" color="sky" title="Prefer to call or visit?" mt="md">
          Our phone number and office address will be shown here soon. In the meantime, the form is the quickest way to reach us.
        </Alert>
      )}
    </aside>
  )
}

/** The fastest ways to reach the team, as two buttons under the page description. */
function QuickContact() {
  return (
    <div className="contact-ways">
      <div className="contact-ways-row">
        {company.phone && (
          <a className="contact-way" href={`tel:${company.phone.replace(/\s/g, '')}`}>
            <span className="contact-way-icon" aria-hidden><IconPhone /></span>
            <span><span className="contact-way-label">Call us</span><span className="contact-way-value">{company.phone}</span></span>
          </a>
        )}
        {company.email && (
          <a className="contact-way" href={`mailto:${company.email}`}>
            <span className="contact-way-icon" aria-hidden><IconMail /></span>
            <span><span className="contact-way-label">Email us</span><span className="contact-way-value">{company.email}</span></span>
          </a>
        )}
      </div>
      <a className="lp-hero-link contact-ways-form" href="#message">Or send us a message below <span aria-hidden>↓</span></a>
    </div>
  )
}

const icon = { width: 20, height: 20, viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', strokeWidth: 1.8, strokeLinecap: 'round' as const, strokeLinejoin: 'round' as const }
function IconPhone() { return <svg {...icon}><path d="M22 16.9v3a2 2 0 0 1-2.2 2 19.8 19.8 0 0 1-8.6-3.1 19.5 19.5 0 0 1-6-6A19.8 19.8 0 0 1 2.1 4.2 2 2 0 0 1 4.1 2h3a2 2 0 0 1 2 1.7c.1 1 .4 1.9.7 2.8a2 2 0 0 1-.5 2.1L8 9.9a16 16 0 0 0 6 6l1.3-1.3a2 2 0 0 1 2.1-.4c.9.3 1.8.6 2.8.7a2 2 0 0 1 1.7 2z" /></svg> }
function IconMail() { return <svg {...icon}><rect x="3" y="5" width="18" height="14" rx="2" /><path d="M3 7l9 6 9-6" /></svg> }
