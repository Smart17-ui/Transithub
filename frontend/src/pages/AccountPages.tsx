import { useEffect, useState } from 'react'
import {
  Alert, Badge, Button, Checkbox, Group, Paper, SegmentedControl, SimpleGrid, Stack, Switch, Text, TextInput,
  useMantineColorScheme,
} from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { IconDeviceMobile, IconKey, IconLogout, IconPalette, IconSettings, IconShieldLock, IconUser } from '@tabler/icons-react'
import { api } from '../api/client'
import { userManager } from '../auth/oidc'
import { ApiError, useMe } from '../components/common'
import { PageHeader } from '../components/PageHeader'
import { categoryLabel } from '../lib/activity'

/**
 * The signed-in person's own profile and settings (WS-2, WS-3). Passwords and authenticator
 * apps are changed on the sign-in service's own screens (it asks for the current password
 * first), so TransitHub never handles them.
 */
const roleNames: Record<string, string> = {
  PLATFORM_ADMINISTRATOR: 'Platform Administrator', VERIFICATION_OFFICER: 'Compliance Officer',
  REGISTRATION_OFFICER: 'Registration Officer', ONBOARDING_SUPERVISOR: 'Onboarding Supervisor',
  COMPANY_ADMINISTRATOR: 'Company Administrator', OPERATIONS_MANAGER: 'Operations Manager',
  TICKET_AGENT: 'Ticket Agent', TICKET_SUPERVISOR: 'Ticket Supervisor', CONDUCTOR: 'Conductor',
}

export function ProfilePage({ token }: { token: string }) {
  const qc = useQueryClient()
  const profile = useQuery({ queryKey: ['profile'], queryFn: () => api.profile(token) })
  const [name, setName] = useState('')
  const [phone, setPhone] = useState('')
  useEffect(() => {
    if (profile.data) { setName(profile.data.displayName); setPhone(profile.data.phone ?? '') }
  }, [profile.data])
  const save = useMutation({
    mutationFn: () => api.updateProfile(token, { displayName: name.trim(), phone: phone.trim() || null }),
    onSuccess: (p) => { qc.setQueryData(['profile'], p); qc.invalidateQueries({ queryKey: ['me'] }) },
  })
  const p = profile.data
  const changed = !!p && (name.trim() !== p.displayName || (phone.trim() || null) !== (p.phone ?? null))
  return (
    <Stack gap="lg">
      <PageHeader icon={IconUser} section="Account" title="Your profile" description="Your details on TransitHub. Keep your name and phone up to date." />
      {profile.error && <ApiError error={profile.error} />}
      {p && (
        <SimpleGrid cols={{ base: 1, md: 2 }} spacing="lg">
          <Paper className="panel" radius="lg" p="lg">
            <Stack gap="sm">
              <TextInput label="Full name" value={name} onChange={(e) => setName(e.currentTarget.value)} />
              <TextInput label="Email" value={p.email ?? ''} readOnly
                description="Your email is how you sign in. To change it, ask your Company Administrator (TransitHub staff: a Platform Administrator)." />
              <TextInput label="Phone" placeholder="0977 123 456" value={phone} onChange={(e) => setPhone(e.currentTarget.value)} />
              {save.error && <ApiError error={save.error} />}
              {save.isSuccess && !changed && <Text size="sm" c="teal">Saved.</Text>}
              <Button color="teal" radius="xl" w="fit-content" disabled={!changed || !name.trim()} loading={save.isPending} onClick={() => save.mutate()}>
                Save changes
              </Button>
            </Stack>
          </Paper>
          <Paper className="panel" radius="lg" p="lg">
            <Text fw={700} mb="xs">Your roles</Text>
            <Stack gap={6}>
              {p.roles.map((r) => (
                <Group key={`${r.role}-${r.companyName}`} justify="space-between">
                  <Text size="sm">{roleNames[r.role] ?? r.role}</Text>
                  <Badge variant="light" color="teal">{r.companyName ?? 'TransitHub'}</Badge>
                </Group>
              ))}
              {p.roles.length === 0 && <Text size="sm" c="dimmed">No roles yet.</Text>}
            </Stack>
            <Text size="xs" c="dimmed" mt="sm">Roles are given by your administrator. You can't change your own.</Text>
            <Text size="xs" c="dimmed" mt="xs">On TransitHub since {new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'long', year: 'numeric' }).format(new Date(p.memberSince))}.</Text>
          </Paper>
        </SimpleGrid>
      )}
    </Stack>
  )
}

export function SettingsPage({ token, onSignOut }: { token: string; onSignOut: () => void }) {
  const { can } = useMe(token)
  const seesNotifications = can('audit.view') || can('sales.view')
  return (
    <Stack gap="lg">
      <PageHeader icon={IconSettings} section="Account" title="Settings" description="Security, how TransitHub looks, and what you're told about." />
      <SimpleGrid cols={{ base: 1, md: 2 }} spacing="lg">
        <Security token={token} onSignOut={onSignOut} />
        <Appearance />
        {seesNotifications && <NotificationChoices token={token} />}
      </SimpleGrid>
    </Stack>
  )
}

/** Opens the sign-in service's own secure screen for the action, then comes back here. */
function startAction(action: 'UPDATE_PASSWORD' | 'CONFIGURE_TOTP') {
  void userManager.signinRedirect({ extraQueryParams: { kc_action: action }, state: { returnTo: '/settings' } })
}

function Security({ token, onSignOut }: { token: string; onSignOut: () => void }) {
  const everywhere = useMutation({ mutationFn: () => api.signOutEverywhere(token), onSuccess: onSignOut })
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group gap="xs" mb="xs"><IconShieldLock size={18} /><Text fw={700}>Security</Text></Group>
      <Text size="sm" c="dimmed" mb="md">These open TransitHub's secure sign-in page, which asks for your current password first.</Text>
      <Stack gap="sm">
        <Button variant="light" color="teal" radius="xl" leftSection={<IconKey size={16} />} onClick={() => startAction('UPDATE_PASSWORD')}>
          Change password
        </Button>
        <Button variant="light" color="teal" radius="xl" leftSection={<IconDeviceMobile size={16} />} onClick={() => startAction('CONFIGURE_TOTP')}>
          Set up or replace your authenticator app
        </Button>
        <Button variant="light" color="red" radius="xl" leftSection={<IconLogout size={16} />} loading={everywhere.isPending}
          onClick={() => everywhere.mutate()}>Sign out on all devices</Button>
        <Text size="xs" c="dimmed">Lost a phone, or signed in on a shared computer? Signing out on all devices ends every session, including this one.</Text>
        {everywhere.error && <ApiError error={everywhere.error} />}
      </Stack>
    </Paper>
  )
}

function Appearance() {
  const { colorScheme, setColorScheme } = useMantineColorScheme()
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group gap="xs" mb="xs"><IconPalette size={18} /><Text fw={700}>Appearance</Text></Group>
      <Text size="sm" c="dimmed" mb="md">Saved on this device.</Text>
      <SegmentedControl fullWidth value={colorScheme} onChange={(v) => setColorScheme(v as 'light' | 'dark' | 'auto')}
        data={[{ value: 'light', label: 'Light' }, { value: 'dark', label: 'Dark' }, { value: 'auto', label: 'Match my device' }]} />
    </Paper>
  )
}

function NotificationChoices({ token }: { token: string }) {
  const qc = useQueryClient()
  const settings = useQuery({ queryKey: ['my-settings'], queryFn: () => api.mySettings(token) })
  const save = useMutation({
    mutationFn: (next: { hiddenCategories: string[]; emailAlerts: boolean }) => api.updateMySettings(token, next),
    onSuccess: (s) => { qc.setQueryData(['my-settings'], s); qc.invalidateQueries({ queryKey: ['activity'] }) },
  })
  const s = settings.data
  return (
    <Paper className="panel" radius="lg" p="lg" style={{ gridColumn: '1 / -1' }}>
      <Text fw={700} mb="xs">Notifications</Text>
      {settings.error && <ApiError error={settings.error} />}
      {s && (
        <SimpleGrid cols={{ base: 1, md: 2 }} spacing="lg">
          <Stack gap={6}>
            <Text size="sm" c="dimmed">Show in my list:</Text>
            {s.categories.map((c) => (
              <Checkbox key={c} label={categoryLabel[c] ?? c} checked={!s.hiddenCategories.includes(c)}
                onChange={(e) => save.mutate({
                  emailAlerts: s.emailAlerts,
                  hiddenCategories: e.currentTarget.checked ? s.hiddenCategories.filter((h) => h !== c) : [...s.hiddenCategories, c],
                })} />
            ))}
          </Stack>
          <Stack gap="xs">
            <Switch label="Email me when something is waiting for me" checked={s.emailAlerts}
              onChange={(e) => save.mutate({ hiddenCategories: s.hiddenCategories, emailAlerts: e.currentTarget.checked })} />
            <Text size="xs" c="dimmed">For example a refund to approve or a cash-up to check. Changes to your company's payout account are always emailed to administrators.</Text>
            {save.error && <ApiError error={save.error} />}
            <Alert color="gray" variant="light">Your own actions never appear in your notifications.</Alert>
          </Stack>
        </SimpleGrid>
      )}
    </Paper>
  )
}
