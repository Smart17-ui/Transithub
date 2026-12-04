import { afterEach, describe, expect, it, vi } from 'vitest'
import { api, onRenewToken, onSessionEnded } from './client'

/** A fake server: answers 401 to any token but `fresh`, and 200 to `fresh`. */
function serverAccepting(fresh: string) {
  const fetchMock = vi.fn(async (_url: string, init: RequestInit) => {
    const auth = (init.headers as Record<string, string>).Authorization
    return auth === `Bearer ${fresh}`
      ? new Response(JSON.stringify({ ok: true }), { status: 200 })
      : new Response(JSON.stringify({ title: 'Authentication required' }), { status: 401 })
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

afterEach(() => {
  vi.unstubAllGlobals()
  onRenewToken(async () => null)
  onSessionEnded(() => {})
})

describe('an expired access token', () => {
  it('is renewed once and the request tried again, without ending the session', async () => {
    const fetchMock = serverAccepting('fresh')
    const renew = vi.fn(async () => 'fresh')
    const ended = vi.fn()
    onRenewToken(renew)
    onSessionEnded(ended)

    await expect(api.me('expired')).resolves.toEqual({ ok: true })
    expect(renew).toHaveBeenCalledTimes(1)
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(ended).not.toHaveBeenCalled()
  })

  it('shares one renewal between pages that wake up together', async () => {
    serverAccepting('fresh')
    const renew = vi.fn(async () => 'fresh')
    onRenewToken(renew)

    await Promise.all([api.me('expired'), api.profile('expired'), api.me('expired')])
    expect(renew).toHaveBeenCalledTimes(1)
  })

  it('ends the session only when no fresh token can be had', async () => {
    serverAccepting('fresh')
    const ended = vi.fn()
    onRenewToken(async () => null)
    onSessionEnded(ended)

    await expect(api.me('expired')).rejects.toMatchObject({ status: 401 })
    expect(ended).toHaveBeenCalledTimes(1)
  })
})
