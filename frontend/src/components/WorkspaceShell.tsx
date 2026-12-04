import { useEffect, useState, type ReactNode } from 'react'
import { AppShell, Avatar, Burger, Group, Menu, NavLink, ScrollArea, Stack, Text, UnstyledButton, useMantineColorScheme } from '@mantine/core'
import { useDisclosure } from '@mantine/hooks'
import { useQuery } from '@tanstack/react-query'
import { Link, NavLink as RouterNavLink, useLocation } from 'react-router'
import {
  IconBuildingCommunity, IconBus, IconCalendarTime, IconChevronDown, IconCloudUpload, IconCoin, IconFileText, IconInbox,
  IconLayoutDashboard, IconLogout, IconMessages, IconMoon, IconRoute, IconShieldCheck, IconSun, IconTicket, IconUsers,
  IconUsersGroup, IconSteeringWheel, IconChartBar, IconBell, IconReceipt, IconWorldWww, IconBuildingBank, IconPercentage, IconUser, IconSettings, type Icon,
} from '@tabler/icons-react'
import { api } from '../api/client'
import { Logo } from '../brand/Logo'
import { NotificationBell } from './NotificationBell'
import { roleNames, useMe } from './common'

/**
 * The signed-in workspace: a sidebar of sections grouped by job (each shown only to the
 * roles that use it), the company's name and code, and a slim top bar with the page
 * title, today's date in Zambia and the user menu. Public pages keep the website header.
 */
type Item = { to: string; label: string; icon: Icon; show: boolean; end?: boolean }
type Group = { title: string | null; items: Item[] }

export function useWorkspaceNav(token: string): Group[] {
  const { me, can } = useMe(token)
  const applicant = !!me && me.roles.length === 0
  const company = can('network.view')
  return [
    { title: null, items: [
      { to: '/', label: 'Overview', icon: IconLayoutDashboard, show: company && !can('registration.view'), end: true },
      { to: '/', label: 'My application', icon: IconFileText, show: applicant, end: true },
    ] },
    { title: 'Ticket office', items: [
      { to: '/counter', label: 'Counter', icon: IconTicket, show: can('ticket.sell') },
      { to: '/tickets', label: can('sales.view') ? 'Tickets sold' : 'My sales', icon: IconReceipt, show: can('sales.view') || can('ticket.sell') },
      { to: '/boarding', label: 'Boarding', icon: IconBus, show: can('boarding.manage') },
      { to: '/supervisor', label: 'Refunds and cash-ups', icon: IconShieldCheck, show: can('refund.approve') || can('shift.confirm') || can('company-user.manage') },
    ] },
    { title: 'Operations', items: [
      { to: '/trips', label: 'Timetable and trips', icon: IconCalendarTime, show: company },
      { to: '/network', label: 'Routes and buses', icon: IconRoute, show: company },
      { to: '/crew', label: 'Crew', icon: IconUsers, show: company },
      { to: '/drivers', label: 'Drivers and conductors', icon: IconSteeringWheel, show: can('trip.manage') },
      { to: '/fares', label: 'Fares and refunds', icon: IconCoin, show: can('fare.manage') || can('sales.view') },
    ] },
    { title: 'Insights', items: [
      { to: '/reports', label: 'Reports', icon: IconChartBar, show: can('sales.view') },
      { to: '/notifications', label: 'Notifications', icon: IconBell, show: can('audit.view') || can('sales.view') },
    ] },
    { title: 'Administration', items: [
      { to: '/company/staff', label: 'Your staff', icon: IconUsersGroup, show: can('company-user.manage') },
      { to: '/online-sales', label: 'Online sales', icon: IconWorldWww, show: can('online-sales.manage') },
    ] },
    { title: 'Onboarding', items: [
      { to: '/', label: 'Applications', icon: IconInbox, show: can('registration.view'), end: true },
      { to: '/records', label: 'Company records', icon: IconBuildingCommunity, show: can('registration.view') },
      { to: '/sync', label: 'Offline sync', icon: IconCloudUpload, show: can('registration.resolve-sync-conflict') },
      { to: '/enquiries', label: 'Enquiries', icon: IconMessages, show: can('enquiry.manage') },
      { to: '/payout-accounts', label: 'Payout accounts', icon: IconBuildingBank, show: can('payout.verify') },
    ] },
    { title: 'Platform', items: [
      { to: '/staff', label: 'TransitHub staff', icon: IconUsers, show: can('platform-user.manage') },
      { to: '/commission-rates', label: 'Commission rates', icon: IconPercentage, show: can('commission.manage') },
    ] },
  ].map((g) => ({ ...g, items: g.items.filter((i) => i.show) })).filter((g) => g.items.length > 0)
}

const zambiaDate = () => new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', weekday: 'long', day: 'numeric', month: 'long' }).format(new Date())
const zambiaTime = () => new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', hour: '2-digit', minute: '2-digit' }).format(new Date())

/** Today's date and the time in Zambia, ticking every 30 seconds. */
function ZambiaClock() {
  const [now, setNow] = useState(() => `${zambiaDate()} · ${zambiaTime()}`)
  useEffect(() => {
    const timer = window.setInterval(() => setNow(`${zambiaDate()} · ${zambiaTime()}`), 30_000)
    return () => window.clearInterval(timer)
  }, [])
  return <span className="ws-clock">{now}</span>
}

export function WorkspaceShell({ token, userName, pageTitle, onSignOut, children }: {
  token: string; userName: string; pageTitle: string | undefined; onSignOut: () => void; children: ReactNode
}) {
  const [opened, { toggle, close }] = useDisclosure()
  const groups = useWorkspaceNav(token)
  const { pathname } = useLocation()
  return (
    <AppShell layout="alt" header={{ height: 60 }} navbar={{ width: 248, breakpoint: "md", collapsed: { mobile: !opened } }} padding={0}>
      <AppShell.Header className="ws-header">
        <Group h="100%" px="lg" justify="space-between" wrap="nowrap">
          <Group gap="sm" wrap="nowrap">
            <Burger opened={opened} onClick={toggle} hiddenFrom="md" size="sm" aria-label="Menu" />
            <Link to="/" className="ws-header-logo" aria-label="TransitHub home"><Logo size={24} /></Link>
            <Text className="ws-crumb" visibleFrom="md">Workspace <span aria-hidden="true">/</span> <strong>{pageTitle ?? 'Overview'}</strong></Text>
          </Group>
          <Group gap="md" wrap="nowrap">
            <Text component="div" visibleFrom="sm"><ZambiaClock /></Text>
            <NotificationBell token={token} />
            <UserMenu token={token} userName={userName} onSignOut={onSignOut} />
          </Group>
        </Group>
      </AppShell.Header>

      <AppShell.Navbar className="ws-nav">
        <div className="ws-nav-brand"><Link to="/" aria-label="TransitHub home"><Logo tone="onDark" size={24} /></Link></div>
        <CompanyCard token={token} />
        <ScrollArea className="ws-nav-scroll" type="hover">
          <Stack gap={18} p="sm">
            {groups.map((g) => (
              <div key={g.title ?? 'top'}>
                {g.title && <Text className="ws-nav-group">{g.title}</Text>}
                <Stack gap={2}>
                  {g.items.map((item) => {
                    const active = item.end ? pathname === item.to : pathname === item.to || pathname.startsWith(item.to + '/')
                    return (
                      <NavLink key={item.to + item.label} component={RouterNavLink} to={item.to} end={item.end} label={item.label}
                        leftSection={<item.icon size={19} stroke={1.7} />} active={active} onClick={close} className="ws-nav-link" />
                    )
                  })}
                </Stack>
              </div>
            ))}
          </Stack>
        </ScrollArea>
        <div className="ws-nav-foot">
          <Text size="xs" c="var(--on-navy-muted)">TransitHub · Bus travel in Zambia, made simple</Text>
        </div>
      </AppShell.Navbar>

      <AppShell.Main className="ws-main">
        <div className="ws-content">{children}</div>
      </AppShell.Main>
    </AppShell>
  )
}

/** The company this person works for, with its TransitHub code. */
function CompanyCard({ token }: { token: string }) {
  const { me } = useMe(token)
  const companyId = me?.companyIds[0]
  const company = useQuery({ queryKey: ['company', companyId], queryFn: () => api.getCompany(token, companyId!), enabled: !!companyId })
  const label = !me ? '' : me.roles.length === 0 ? 'Bus company application'
    : companyId ? company.data?.legalName || 'Your company' : 'TransitHub team'
  return (
    <div className="ws-company">
      <div className="ws-company-mark">{(label || 'T').slice(0, 1).toUpperCase()}</div>
      <div style={{ minWidth: 0 }}>
        <Text fw={700} size="sm" c="#fff" truncate>{label || '…'}</Text>
        <Text size="xs" c="var(--on-navy-muted)" truncate>{companyId ? company.data?.companyCode ?? '' : me?.roles.length ? 'Platform workspace' : 'Self-service'}</Text>
      </div>
    </div>
  )
}

function UserMenu({ token, userName, onSignOut }: { token: string; userName: string; onSignOut: () => void }) {
  const { me } = useMe(token)
  const { colorScheme, toggleColorScheme } = useMantineColorScheme()
  const role = me?.roles.map((r) => roleNames[r] ?? r).join(', ') || (me ? 'Applicant' : '')
  const initials = userName.split(/[\s._@-]+/).filter(Boolean).slice(0, 2).map((p) => p[0]!.toUpperCase()).join('')
  return (
    <Menu position="bottom-end" width={240} shadow="md" radius="md">
      <Menu.Target>
        <UnstyledButton className="ws-user">
          <Group gap={10} wrap="nowrap">
            <Avatar radius="xl" size={34} color="teal" variant="filled">{initials || '?'}</Avatar>
            <div className="ws-user-text">
              <Text size="sm" fw={600} lh={1.2} truncate>{userName}</Text>
              <Text size="xs" c="dimmed" lh={1.2} truncate>{role}</Text>
            </div>
            <IconChevronDown size={16} stroke={1.6} />
          </Group>
        </UnstyledButton>
      </Menu.Target>
      <Menu.Dropdown>
        <Menu.Label>{role}</Menu.Label>
        <Menu.Item leftSection={<IconUser size={16} />} component={Link} to="/profile">Your profile</Menu.Item>
        <Menu.Item leftSection={<IconSettings size={16} />} component={Link} to="/settings">Settings</Menu.Item>
        <Menu.Divider />
        <Menu.Item leftSection={colorScheme === 'dark' ? <IconSun size={16} /> : <IconMoon size={16} />} onClick={toggleColorScheme}>
          {colorScheme === 'dark' ? 'Light mode' : 'Dark mode'}
        </Menu.Item>
        <Menu.Divider />
        <Menu.Item color="red" leftSection={<IconLogout size={16} />} onClick={onSignOut}>Sign out</Menu.Item>
      </Menu.Dropdown>
    </Menu>
  )
}
