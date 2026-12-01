import { IconCheck } from '@tabler/icons-react'

/**
 * Where the passenger is in the online booking (UI-1): choose seats, say who travels,
 * pay, get tickets. Done steps are ticked; the current one stands out.
 */
const STEPS = ['Choose seats', 'Passengers', 'Pay', 'Tickets'] as const

export function BookingSteps({ current }: { current: 0 | 1 | 2 | 3 }) {
  return (
    <ol className="booking-steps" aria-label="Booking steps">
      {STEPS.map((label, i) => {
        const state = i < current ? 'done' : i === current ? 'current' : 'next'
        return (
          <li key={label} className={`booking-step booking-step-${state}`} aria-current={state === 'current' ? 'step' : undefined}>
            <span className="booking-step-dot">{state === 'done' ? <IconCheck size={13} stroke={3} /> : i + 1}</span>
            <span className="booking-step-label">{label}</span>
          </li>
        )
      })}
    </ol>
  )
}
