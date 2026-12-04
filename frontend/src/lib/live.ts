/**
 * How "live" screens stay up to date (decision of 4 December 2026): they reload every 15
 * seconds, and at once when the person comes back to the tab, so a sale at one counter shows
 * on the manager's overview, the other counters' seat maps and the conductor's list within
 * about 15 seconds. Spread into a useQuery call: useQuery({ ..., ...LIVE }).
 */
export const LIVE_SECONDS = 15
export const LIVE = { refetchInterval: LIVE_SECONDS * 1000, refetchOnWindowFocus: true, staleTime: 5_000 } as const
