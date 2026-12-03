import { useState, type FormEvent, type ReactNode } from 'react'
import { Anchor, Button, Checkbox, SegmentedControl, Select, SimpleGrid, Text, TextInput, Textarea, Title } from '@mantine/core'
import {
  IconArrowRight, IconBus, IconCertificate, IconCircleCheckFilled, IconFileUpload, IconHeadset, IconId,
  IconLicense, IconLock, IconPhone, IconShieldCheck, IconUserPlus,
} from '@tabler/icons-react'
import { useMutation } from '@tanstack/react-query'
import { Link, useLocation } from 'react-router'
import { api } from '../api/client'
import { userManager } from '../auth/oidc'
import { company } from '../brand/company'
import { ApiError } from '../components/common'
import { SiteFooter } from '../components/SiteFooter'

/**
 * "Register your company": a split page. On the left, what registering involves; on the
 * right, one card with the two ways in: create an account and apply online (SS-13), or
 * leave details for the team (an enquiry with topic COMPANY_REGISTRATION, completed by an
 * Onboarding Officer with the company). Linking to /register#team opens the second.
 */
type Form = {
  companyName: string
  contactName: string
  phone: string
  email: string
  location: string
  fleetSize: string
  message: string
  consent: boolean
  website: string
}

type Path = 'online' | 'team'

const empty: Form = { companyName: '', contactName: '', phone: '', email: '', location: '', fleetSize: '', message: '', consent: false, website: '' }
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/
const PHONE = /^\+?[0-9 -]{7,20}$/
const fleetSizes = ['1–5 buses', '6–20 buses', '21–50 buses', 'More than 50 buses']

const steps: { icon: ReactNode; title: string; text: string }[] = [
  { icon: <IconUserPlus size={18} stroke={1.8} />, title: 'Apply', text: 'Create your account and fill in your company details, or let our team do it with you.' },
  { icon: <IconFileUpload size={18} stroke={1.8} />, title: 'Send your documents', text: 'Upload them securely. We tell you straight away if anything is missing.' },
  { icon: <IconShieldCheck size={18} stroke={1.8} />, title: 'We check your company', text: 'Our team verifies your details and lets you know the outcome by email.' },
  { icon: <IconBus size={18} stroke={1.8} />, title: 'Get started', text: 'Once approved, you receive your TransitHub company code and set up your buses and routes.' },
]

const documents: { icon: ReactNode; title: string; source: string }[] = [
  { icon: <IconCertificate size={20} stroke={1.6} />, title: 'Certificate of Incorporation', source: 'PACRA' },
  { icon: <IconLicense size={20} stroke={1.6} />, title: 'Road Service Licence', source: 'RTSA' },
  { icon: <IconId size={20} stroke={1.6} />, title: 'NRC or passport', source: 'Each director who will sign' },
]

export function RegisterCompanyPage() {
  const { hash } = useLocation()
  const [path, setPath] = useState<Path>(hash === '#team' ? 'team' : 'online')
  return (
    <div className="landing public-page register-page">
      <section className="reg-shell" aria-labelledby="reg-title">
        <div className="reg-intro">
          <div className="reg-head">
            <span className="reg-badge">For bus companies</span>
            <Title order={1} id="reg-title" className="reg-title">Bring your bus company to TransitHub</Title>
            <Text className="reg-lead">
              Apply online in a few minutes. Once you are approved, you manage your buses, trips and ticket sales in one place.
            </Text>
          </div>

          <div className="reg-details">
          <div className="reg-block">
            <Text className="reg-block-label">How registration works</Text>
            <ol className="reg-steps">
              {steps.map((s, i) => (
                <li key={s.title} className="reg-step">
                  <span className="reg-step-icon" aria-hidden>{s.icon}</span>
                  <div>
                    <Text className="reg-step-title"><span className="reg-step-number">Step {i + 1}</span>{s.title}</Text>
                    <Text className="reg-step-text">{s.text}</Text>
                  </div>
                </li>
              ))}
            </ol>
          </div>

          <div className="reg-block">
            <Text className="reg-block-label">Have these ready</Text>
            <ul className="reg-docs">
              {documents.map((d) => (
                <li key={d.title} className="reg-doc">
                  <span className="reg-doc-icon" aria-hidden>{d.icon}</span>
                  <div>
                    <Text className="reg-doc-title">{d.title}</Text>
                    <Text className="reg-doc-source">{d.source}</Text>
                  </div>
                </li>
              ))}
            </ul>
          </div>
          </div>
        </div>

        <div className="reg-panel">
          <SegmentedControl fullWidth size="md" className="reg-switch" value={path} onChange={(v) => setPath(v as Path)}
            aria-label="How would you like to register?"
            data={[
              { value: 'online', label: <span className="reg-switch-label"><IconUserPlus size={16} stroke={1.8} />Apply online</span> },
              { value: 'team', label: <span className="reg-switch-label"><IconHeadset size={16} stroke={1.8} />Get help from our team</span> },
            ]} />
          <div className="reg-panel-body">
            {path === 'online' ? <ApplyOnline onNeedHelp={() => setPath('team')} /> : <RegisterForm />}
          </div>
          <div className="reg-panel-foot">
            <IconLock size={16} stroke={1.8} aria-hidden />
            <span>Your details are protected under Zambia’s Data Protection Act, 2021.</span>
          </div>
        </div>
      </section>
      <SiteFooter />
    </div>
  )
}

/**
 * Self-service sign-up (Release 1 §9, SS-13): opens the sign-in service's
 * "Create your account" page directly, with what the account is for.
 */
function ApplyOnline({ onNeedHelp }: { onNeedHelp: () => void }) {
  const [error, setError] = useState('')
  const unavailable = () => setError('Our sign-in service isn’t responding right now. Please try again in a moment.')
  const create = () => {
    setError('')
    userManager.signinRedirect({ prompt: 'create', state: { returnTo: '/' } }).catch(unavailable)
  }
  const signIn = () => {
    setError('')
    userManager.signinRedirect({ state: { returnTo: '/' } }).catch(unavailable)
  }
  return (
    <div>
      <Title order={2} className="reg-panel-title">Create your TransitHub account</Title>
      <Text className="reg-panel-lead">
        For the owner, director or manager applying for the company. Use your own email address: once your company is
        approved, the same account manages it.
      </Text>
      <ul className="reg-benefits">
        <li><IconCircleCheckFilled size={20} aria-hidden />Save your application and finish it later</li>
        <li><IconCircleCheckFilled size={20} aria-hidden />Upload your documents from your phone or computer</li>
        <li><IconCircleCheckFilled size={20} aria-hidden />Follow every step of the review in one place</li>
      </ul>
      {error && <Text size="sm" c="var(--th-danger-text)" mb="sm" role="alert">{error}</Text>}
      <Button fullWidth size="lg" color="teal" onClick={create} rightSection={<IconArrowRight size={18} />}>
        Create your account
      </Button>
      <Text size="sm" ta="center" mt="md" c="dimmed">
        Already have an account? <Anchor component="button" type="button" fw={600} onClick={signIn}>Sign in</Anchor>
      </Text>

      <div className="reg-notes">
        <Text size="sm" c="dimmed">
          Prefer not to fill it in yourself?{' '}
          <Anchor component="button" type="button" fw={600} onClick={onNeedHelp}>Our team can help</Anchor>
        </Text>
        <Text size="sm" c="dimmed">
          Travelling? You don’t need an account to book. <Anchor component={Link} to="/find-a-bus" fw={600}>Find a bus</Anchor>
        </Text>
        <Text size="sm" c="dimmed">TransitHub or bus company staff? Your administrator sets up your account.</Text>
      </div>
    </div>
  )
}

function RegisterForm() {
  const [form, setForm] = useState<Form>(empty)
  const [touched, setTouched] = useState(false)
  const set = <K extends keyof Form>(key: K, value: Form[K]) => setForm((f) => ({ ...f, [key]: value }))

  const send = useMutation({
    mutationFn: () => api.submitEnquiry({
      topic: 'COMPANY_REGISTRATION',
      fullName: form.contactName.trim(),
      email: form.email.trim(),
      phone: form.phone.trim(),
      companyName: form.companyName.trim(),
      message: [
        'Registration request from the website.',
        `Company: ${form.companyName.trim()}`,
        form.location.trim() && `Based in: ${form.location.trim()}`,
        form.fleetSize && `Fleet size: ${form.fleetSize}`,
        form.message.trim() && `Message: ${form.message.trim()}`,
      ].filter(Boolean).join('\n'),
      consentGiven: form.consent,
      website: form.website,
    }),
  })

  const errors = {
    companyName: !form.companyName.trim() ? 'Please enter your company name' : null,
    contactName: !form.contactName.trim() ? 'Please enter your name' : null,
    phone: !form.phone.trim() ? 'Please enter a phone number we can call'
      : !PHONE.test(form.phone.trim()) ? 'Please enter a valid phone number, for example +260 977 123 456' : null,
    email: !form.email.trim() ? 'Please enter your email address'
      : !EMAIL.test(form.email.trim()) ? 'Please enter a valid email address' : null,
    consent: !form.consent ? 'Please confirm so that we can contact you' : null,
  }
  const valid = Object.values(errors).every((e) => !e)
  const show = (error: string | null) => (touched ? error : null)

  function submit(event: FormEvent) {
    event.preventDefault()
    setTouched(true)
    if (valid) send.mutate()
  }

  if (send.isSuccess) {
    return (
      <div className="reg-success">
        <span className="reg-success-mark" aria-hidden><IconCircleCheckFilled size={44} /></span>
        <Title order={2} className="reg-panel-title">Thank you, we have your request</Title>
        <Text className="reg-panel-lead">
          Our team will contact <b>{form.contactName.trim()}</b> on <b>{form.phone.trim()}</b> to start the registration of{' '}
          <b>{form.companyName.trim()}</b>.
        </Text>
        {send.data.reference && (
          <div className="reg-reference">
            <Text size="xs" c="dimmed" tt="uppercase" fw={600} lts={0.6}>Your reference</Text>
            <Text fw={700} size="lg">{send.data.reference}</Text>
          </div>
        )}
        <Button component={Link} to="/" variant="default" mt="xl">Back to the home page</Button>
      </div>
    )
  }

  return (
    <form onSubmit={submit} noValidate>
      <Title order={2} className="reg-panel-title">Let our team register you</Title>
      <Text className="reg-panel-lead">
        Leave your details and we’ll call you to complete the registration together. It takes about two minutes.
      </Text>

      <div className="reg-fields">
        <TextInput label="Company name" required size="md" autoComplete="organization" placeholder="As registered with PACRA"
          value={form.companyName} error={show(errors.companyName)} onChange={(e) => set('companyName', e.currentTarget.value)} maxLength={200} />
        <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="md" verticalSpacing="md">
          <TextInput label="Your name" required size="md" autoComplete="name" value={form.contactName} error={show(errors.contactName)}
            onChange={(e) => set('contactName', e.currentTarget.value)} maxLength={200} />
          <TextInput label="Phone number" required size="md" type="tel" autoComplete="tel" placeholder="+260 …" value={form.phone}
            error={show(errors.phone)} onChange={(e) => set('phone', e.currentTarget.value)} />
          <TextInput label="Email address" required size="md" type="email" autoComplete="email" value={form.email}
            error={show(errors.email)} onChange={(e) => set('email', e.currentTarget.value)} maxLength={254} />
          <TextInput label="Town or district" size="md" placeholder="e.g. Lusaka" value={form.location}
            onChange={(e) => set('location', e.currentTarget.value)} maxLength={100} />
        </SimpleGrid>
        <Select label="How many buses do you run?" size="md" placeholder="Choose one (optional)" data={fleetSizes}
          value={form.fleetSize || null} onChange={(v) => set('fleetSize', v ?? '')} clearable />
        <Textarea label="Anything else we should know?" size="md" placeholder="Optional, for example your main routes"
          autosize minRows={3} maxLength={2000} value={form.message} onChange={(e) => set('message', e.currentTarget.value)} />
      </div>

      <div className="hp-field" aria-hidden="true">
        <label>Leave this field empty<input tabIndex={-1} autoComplete="off" value={form.website}
          onChange={(e) => set('website', e.currentTarget.value)} /></label>
      </div>

      <Checkbox mt="lg" checked={form.consent} error={show(errors.consent)} onChange={(e) => set('consent', e.currentTarget.checked)}
        label="I agree that TransitHub may use these details to contact me about registering my company, in line with the Data Protection Act, 2021." />

      {send.error && <ApiError error={send.error} />}
      <Button type="submit" fullWidth size="lg" color="teal" mt="lg" loading={send.isPending} rightSection={<IconArrowRight size={18} />}>
        Send registration request
      </Button>
      {company.phone && (
        <Text size="sm" ta="center" c="dimmed" mt="md">
          <IconPhone size={14} style={{ verticalAlign: '-2px', marginRight: 4 }} aria-hidden />
          Prefer to talk first? Call us on <Anchor href={`tel:${company.phone.replace(/\s/g, '')}`} fw={600}>{company.phone}</Anchor>
        </Text>
      )}
    </form>
  )
}
