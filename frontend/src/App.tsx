import { useEffect, useRef, useState, type ReactNode } from 'react'
import { AppShell, Button, Container, Group, Paper, Text, Title } from '@mantine/core'
import { Link, NavLink, Navigate, Route, Routes, useLocation, useNavigate } from 'react-router'
import type { User } from 'oidc-client-ts'
import { userManager } from './auth/oidc'
import { onRenewToken, onSessionEnded } from './api/client'
import { Logo } from './brand/Logo'
import { CenterMessage } from './components/common'
import { WorkspaceShell } from './components/WorkspaceShell'
import { ColorSchemeToggle } from './components/ColorSchemeToggle'
import { MobileMenu, siteLinks } from './components/MobileMenu'
import { AboutPage } from './pages/AboutPage'
import { ContactPage } from './pages/ContactPage'
import { EnquiriesPage } from './pages/EnquiriesPage'
import { LandingPage } from './pages/LandingPage'
import { ServicesPage } from './pages/ServicesPage'
import { SupportPage } from './pages/SupportPage'
import { RegisterCompanyPage } from './pages/RegisterCompanyPage'
import { ScrollToLocation } from './components/PublicPage'
import { NewRegistrationPage } from './pages/NewRegistrationPage'
import { QueuePage } from './pages/QueuePage'
import { RegistrationPage } from './pages/RegistrationPage'
import { ApplicationPage } from './pages/ApplicationPage'
import { RecordsPage } from './pages/RecordsPage'
import { StaffPage } from './pages/StaffPage'
import { CompanyStaffPage } from './pages/CompanyStaffPage'
import { CommissionRatesPage, OnlineSalesPage, PayoutAccountsPage } from './pages/OnlineSalesPage'
import { FindBusPage } from './pages/FindBusPage'
import { BookingPage, BookTripPage, TicketLinkPage } from './pages/BookingPages'
import { ManageBookingPage } from './pages/ManageBookingPage'
import { ProfilePage, SettingsPage } from './pages/AccountPages'
import { NetworkPage } from './pages/NetworkPage'
import { TripsPage } from './pages/TripsPage'
import { DriversPage } from './pages/DriversPage'
import { CrewPage } from './pages/CrewPage'
import { ReportsPage } from './pages/ReportsPage'
import { TicketsPage } from './pages/TicketsPage'
import { NotificationsPage } from './pages/NotificationsPage'
import { CounterPage } from './pages/CounterPage'
import { FaresPage } from './pages/FaresPage'
import { TicketPage } from './pages/TicketPage'
import { BoardingPage } from './pages/BoardingPage'
import { SupervisorPage } from './pages/SupervisorPage'
import { InvitationPage } from './pages/InvitationPage'
import { SyncPage } from './pages/SyncPage'
import { SignInPage } from './pages/SignInPage'

function App() {
  const [user, setUser] = useState<User | null>(null)
  const [authReady, setAuthReady] = useState(false)
  const [authError, setAuthError] = useState('')
  const location = useLocation()

  useEffect(() => {
    if (window.location.pathname === '/auth/callback') return
    userManager.getUser().then(async (current) => {
      // An expired access token with a valid refresh token: renew quietly instead of signing out.
      if (current?.expired && current.refresh_token) {
        current = await userManager.signinSilent().catch(() => null)
      }
      setUser(current && !current.expired ? current : null)
      setAuthReady(true)
    }).catch(() => setAuthReady(true))
    // The session ended (server said 401, or background renewal failed): forget the old
    // sign-in and go straight to the sign-in page, returning here afterwards. Once only.
    let ending = false
    const endSession = () => {
      if (ending) return
      ending = true
      const returnTo = window.location.pathname + window.location.search
      void userManager.removeUser().finally(() => {
        sessionStorage.setItem('transithub.session-ended', '1')
        void userManager.signinRedirect({ redirectMethod: 'replace', state: { returnTo } })
      })
    }
    onSessionEnded(endSession)
    // A page that wakes up with an expired access token gets a fresh one from the refresh
    // token (the new sign-in reaches every page through userLoaded); null if the session is over.
    onRenewToken(async () => {
      const renewed = await userManager.signinSilent().catch(() => null)
      return renewed && !renewed.expired ? renewed.access_token : null
    })
    userManager.events.addSilentRenewError(endSession)
    const onLoaded = (loaded: User) => setUser(loaded)
    const onUnloaded = () => setUser(null)
    userManager.events.addUserLoaded(onLoaded)
    userManager.events.addUserUnloaded(onUnloaded)
    return () => {
      userManager.events.removeUserLoaded(onLoaded)
      userManager.events.removeUserUnloaded(onUnloaded)
      userManager.events.removeSilentRenewError(endSession)
    }
  }, [])

  // Goes straight to the sign-in service. "replace" keeps the /sign-in hop out of
  // the history, so Back from the sign-in service returns to the page before it.
  async function signIn() {
    setAuthError('')
    const here = window.location.pathname
    const returnTo = here === '/sign-in' || here === '/auth/callback' ? '/' : here + window.location.search
    try { await userManager.signinRedirect({ redirectMethod: 'replace', state: { returnTo } }) }
    catch (error) { setAuthError(error instanceof Error ? error.message : 'Unable to start sign-in.') }
  }

  async function signOut() {
    await userManager.signoutRedirect()
  }

  // One sign-in for TransitHub staff and company users; roles decide what each sees.
  const signInPage = <SignInPage loading={!authReady} error={authError} onSignIn={signIn} />
  const signedIn = (page: ReactNode) => user ? page : signInPage

  const routes = (
          <Routes>
            <Route path="/auth/callback" element={<AuthCallback onSignedIn={setUser} />} />
            <Route path="/" element={user ? <QueuePage token={user.access_token} /> : <LandingPage />} />
            <Route path="/services" element={<ServicesPage />} />
            <Route path="/services/:audience" element={<ServicesPage />} />
            <Route path="/support" element={<SupportPage />} />
            <Route path="/about" element={<AboutPage />} />
            <Route path="/contact" element={<ContactPage />} />
            <Route path="/register" element={<RegisterCompanyPage />} />
            <Route path="/find-a-bus" element={<FindBusPage />} />
            <Route path="/find-a-bus/:tripId" element={<BookTripPage />} />
            <Route path="/booking/:id" element={<BookingPage />} />
            <Route path="/t/:link" element={<TicketLinkPage />} />
            <Route path="/manage-booking" element={<ManageBookingPage />} />
            <Route path="/sign-in" element={user ? <Navigate to="/" replace /> : signInPage} />
            <Route path="/sync" element={signedIn(user && <SyncPage token={user.access_token} />)} />
            <Route path="/invitation" element={<InvitationPage token={user?.access_token ?? null} />} />
            <Route path="/staff" element={signedIn(user && <StaffPage token={user.access_token} />)} />
            <Route path="/counter" element={signedIn(user && <CounterPage token={user.access_token} />)} />
            <Route path="/boarding" element={signedIn(user && <BoardingPage token={user.access_token} />)} />
            <Route path="/supervisor" element={signedIn(user && <SupervisorPage token={user.access_token} />)} />
            <Route path="/fares" element={signedIn(user && <FaresPage token={user.access_token} />)} />
            <Route path="/tickets/:id" element={signedIn(user && <TicketPage token={user.access_token} />)} />
            <Route path="/tickets" element={signedIn(user && <TicketsPage token={user.access_token} />)} />
            <Route path="/reports" element={signedIn(user && <ReportsPage token={user.access_token} />)} />
            <Route path="/notifications" element={signedIn(user && <NotificationsPage token={user.access_token} />)} />
            <Route path="/profile" element={signedIn(user && <ProfilePage token={user.access_token} />)} />
            <Route path="/settings" element={signedIn(user && <SettingsPage token={user.access_token} onSignOut={signOut} />)} />
            <Route path="/trips" element={signedIn(user && <TripsPage token={user.access_token} />)} />
            <Route path="/drivers" element={signedIn(user && <DriversPage token={user.access_token} />)} />
            <Route path="/crew" element={signedIn(user && <CrewPage token={user.access_token} />)} />
            <Route path="/network" element={signedIn(user && <NetworkPage token={user.access_token} />)} />
            <Route path="/company/staff" element={signedIn(user && <CompanyStaffPage token={user.access_token} />)} />
            <Route path="/online-sales" element={signedIn(user && <OnlineSalesPage token={user.access_token} />)} />
            <Route path="/payout-accounts" element={signedIn(user && <PayoutAccountsPage token={user.access_token} />)} />
            <Route path="/commission-rates" element={signedIn(user && <CommissionRatesPage token={user.access_token} />)} />
            <Route path="/registrations/new" element={signedIn(user && <NewRegistrationPage token={user.access_token} />)} />
            <Route path="/enquiries" element={signedIn(user && <EnquiriesPage token={user.access_token} />)} />
            <Route path="/registrations/:id" element={signedIn(user && <RegistrationPage token={user.access_token} />)} />
            <Route path="/records" element={signedIn(user && <RecordsPage token={user.access_token} />)} />
            <Route path="/application/:id" element={signedIn(user && <ApplicationPage token={user.access_token} />)} />
            <Route path="*" element={<Navigate to="/" replace />} />
          </Routes>
  )

  // Signed in: the workspace (sidebar, page title, user menu). The public website keeps its own header.
  if (user && !isPublicPath(location.pathname)) {
    return (
      <WorkspaceShell token={user.access_token} userName={user.profile.name || user.profile.preferred_username || 'You'}
        pageTitle={workspaceTitle(location.pathname)} onSignOut={signOut}>
        <ScrollToLocation />
        <PageTitle signedIn />
        {routes}
      </WorkspaceShell>
    )
  }

  return (
    <AppShell header={{ height: 72 }} padding={0}>
      <AppShell.Header className="topbar">
        <Container size="xl" className="topbar-inner">
          <Group gap="lg">
            <Link to="/" className="brand" aria-label="TransitHub home"><Logo tone="onDark" size={28} /></Link>
          </Group>
          <Group gap="md">
            {authReady && (
              <nav className="topbar-nav" aria-label="Main">
                {siteLinks.map((link) => <NavLink key={link.to} to={link.to} end={link.end}>{link.label}</NavLink>)}
              </nav>
            )}
            <span className="topbar-theme"><ColorSchemeToggle /></span>
            {user ? (
              <Button color="teal" radius="xl" size="sm" component={Link} to="/" className="topbar-signin">Open workspace</Button>
            ) : authReady && (
              <>
                <Button color="teal" radius="xl" size="sm" component={Link} to="/sign-in" className="topbar-signin">Sign in</Button>
                <MobileMenu />
              </>
            )}
          </Group>
        </Container>
      </AppShell.Header>
      <AppShell.Main>
        <Container size="xl" className="page-shell">
          <ScrollToLocation />
          <PageTitle signedIn={!!user} />
          {routes}
        </Container>
      </AppShell.Main>
    </AppShell>
  )
}

/** Website pages that stay public even when someone is signed in. */
const PUBLIC_PATHS = ['/find-a-bus', '/manage-booking', '/services', '/services/travellers', '/services/companies', '/support', '/about', '/contact', '/register', '/sign-in', '/auth/callback']
/** Online booking pages (a trip's seats, a booking) are public too: passengers have no account. */
const isPublicPath = (path: string) => PUBLIC_PATHS.includes(path) || path.startsWith('/find-a-bus/') || path.startsWith('/booking/') || path.startsWith('/t/')

/** The name of each workspace page: shown in its header and the browser tab. */
function workspaceTitle(pathname: string): string | undefined {
  if (pathname.startsWith('/tickets/')) return 'Ticket'
  if (pathname === '/registrations/new') return 'New registration'
  if (pathname.startsWith('/registrations/')) return 'Registration'
  if (pathname.startsWith('/application/')) return 'My application'
  return ({
    '/': 'Overview', '/enquiries': 'Enquiries', '/records': 'Company records', '/staff': 'TransitHub staff',
    '/company/staff': 'Your staff', '/network': 'Routes and buses', '/trips': 'Timetable and trips', '/drivers': 'Drivers and conductors', '/crew': 'Crew', '/counter': 'Counter',
    '/fares': 'Fares and refunds', '/boarding': 'Boarding', '/supervisor': 'Refunds and cash-ups', '/sync': 'Offline sync',
    '/invitation': 'Your invitation', '/tickets': 'Tickets sold', '/reports': 'Reports', '/notifications': 'Notifications',
    '/online-sales': 'Online sales', '/payout-accounts': 'Payout accounts', '/commission-rates': 'Commission rates',
    '/profile': 'Your profile', '/settings': 'Settings',
  } as Record<string, string>)[pathname]
}

/** Names the browser tab after the page: the public site for visitors, the workspace for staff. */
function PageTitle({ signedIn }: { signedIn: boolean }) {
  const { pathname } = useLocation()
  useEffect(() => {
    const publicTitles: Record<string, string> = {
      '/': 'Bus travel in Zambia, made simple',
      '/find-a-bus': 'Find a bus',
      '/manage-booking': 'Manage booking',
      '/services': 'Services',
      '/services/travellers': 'Services for travellers',
      '/services/companies': 'Services for bus companies',
      '/support': 'Help and support',
      '/about': 'About us',
      '/contact': 'Contact us',
      '/register': 'Register your bus company',
      '/sign-in': 'Sign in',
      '/invitation': 'Your invitation',
    }
    const staffTitle = workspaceTitle(pathname)
    const publicTitle = publicTitles[pathname]
      ?? (pathname.startsWith('/find-a-bus/') ? 'Choose your seats' : pathname.startsWith('/booking/') ? 'Your booking' : pathname.startsWith('/t/') ? 'Your tickets' : undefined)
    const page = signedIn ? staffTitle ?? publicTitle : publicTitle ?? 'Sign in'
    document.title = page ? `TransitHub · ${page}` : 'TransitHub'
  }, [pathname, signedIn])
  return null
}

const RETRY_KEY = 'transithub.signin-retry'

function AuthCallback({ onSignedIn }: { onSignedIn: (user: User) => void }) {
  const navigate = useNavigate()
  const [error, setError] = useState('')
  const handled = useRef(false)
  useEffect(() => {
    if (handled.current) return
    handled.current = true
    userManager.signinRedirectCallback().then((user) => {
      onSignedIn(user)
      const returnTo = (user.state as { returnTo?: string } | undefined)?.returnTo
      navigate(returnTo?.startsWith('/') ? returnTo : '/', { replace: true })
    }).catch(async () => {
      // Usually harmless: the sign-in finished in another tab (for example after
      // "Confirm my email" opened a new one), or this page was reloaded, so its
      // one-time sign-in ticket is already used. Recover instead of showing an error.
      const existing = await userManager.getUser().catch(() => null)
      if (existing && !existing.expired) {
        onSignedIn(existing)
        navigate('/', { replace: true })
        return
      }
      // Still signed in at the sign-in service: one fresh attempt returns at once.
      const last = Number(sessionStorage.getItem(RETRY_KEY) ?? 0)
      if (Date.now() - last > 60_000) {
        sessionStorage.setItem(RETRY_KEY, String(Date.now()))
        try { await userManager.signinRedirect({ redirectMethod: 'replace', state: { returnTo: '/' } }); return }
        catch { /* fall through to the message */ }
      }
      setError('We couldn’t finish signing you in. Please try again.')
    })
  }, [navigate, onSignedIn])

  if (error) {
    return (
      <Paper className="panel center-message" radius="lg" p="xl">
        <Title order={3}>Sign-in didn’t finish</Title>
        <Text c="dimmed" mt="xs">{error} If you just confirmed your email, your account is ready: simply sign in.</Text>
        <Group mt="lg" gap="sm" justify="center">
          <Button radius="xl" color="teal" onClick={() => {
            sessionStorage.removeItem(RETRY_KEY)
            void userManager.signinRedirect({ redirectMethod: 'replace', state: { returnTo: '/' } })
          }}>Sign in</Button>
          <Button radius="xl" variant="default" component={Link} to="/">Back to home</Button>
        </Group>
      </Paper>
    )
  }
  return <CenterMessage title="Signing you in" detail="Just a moment…" />
}

export default App
