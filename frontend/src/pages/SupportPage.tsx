import type { ReactNode } from 'react'
import { Accordion, Button, Paper, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import { IconArrowRight, IconMail, IconMessage2, IconPhone, IconSearch, IconTicket } from '@tabler/icons-react'
import { company } from '../brand/company'
import { PublicPage } from '../components/PublicPage'

/** Help for passengers: the questions they ask most, and how to reach a person. */
type Question = { q: string; a: ReactNode }

const topics: Array<{ title: string; questions: Question[] }> = [
  {
    title: 'Booking and tickets',
    questions: [
      { q: 'How long are my seats kept while I pay?',
        a: 'When you choose your seats, they are kept for you for 10 minutes while you pay. You can book up to 6 seats at a time, one for each passenger.' },
      { q: 'I paid, but I haven’t received my ticket SMS.',
        a: 'Your tickets show on the booking page as soon as your payment goes through, and we send them to the phone number you booked with. If the SMS hasn’t arrived after a few minutes, contact us with that phone number and the time you paid, and we will help you.' },
      { q: 'Where do I find my booking reference?',
        a: 'It starts with BK and is in the text message we sent after you paid. It is also on your booking page.' },
      { q: 'Can I still buy a ticket at the booking office?',
        a: 'Yes. Booking offices and TransitHub share the same seat map, so a seat is never sold twice.' },
    ],
  },
  {
    title: 'Payments and refunds',
    questions: [
      { q: 'How can I pay?',
        a: 'With MTN MoMo, Airtel Money or Zamtel Money. You approve the payment on your own phone.' },
      { q: 'My payment went through after my 10 minutes ran out.',
        a: 'We give you another free seat on the same bus and tell you by SMS. If the bus is full by then, you get a full refund automatically, to the number you paid from.' },
      { q: 'How do I cancel and get a refund?',
        a: <>Open <Link to="/manage-booking">Manage booking</Link> and cancel the ticket. How much you get back depends on the bus company’s refund policy and how close it is to departure; you see the amount before you confirm. Once the bus company approves it, the money goes back to the number you paid from.</> },
    ],
  },
  {
    title: 'Changes and safety',
    questions: [
      { q: 'A name on my ticket is spelt wrongly.',
        a: <>You can correct it in <Link to="/manage-booking">Manage booking</Link> until online sales for your bus close. You keep your seat. Changing a ticket between adult and child means cancelling it and booking again.</> },
      { q: 'Someone asked me for the code from my SMS.',
        a: 'Don’t share it. TransitHub staff and bus company staff will never ask you for this code. It only lets you open your own booking.' },
      { q: 'Who runs my bus?',
        a: 'Your ticket shows the bus company running your trip. TransitHub checks every company before it can sell tickets. For questions about the journey itself, such as luggage or delays on the day, the bus company’s booking office can help.' },
    ],
  },
]

export function SupportPage() {
  return (
    <PublicPage eyebrow="Help and support" title="How can we help?"
      lead="Answers to the questions travellers ask most, and how to reach our team when you need a person.">
      <section className="landing-section" aria-label="Help and support">
        <div className="support-quick">
          <QuickLink to="/manage-booking" icon={<IconTicket size={20} />} title="Change or cancel a booking" text="Correct a name or cancel a ticket" />
          <QuickLink to="/find-a-bus" icon={<IconSearch size={20} />} title="Find a bus" text="See times, prices and seats" />
          <QuickLink to="/contact" icon={<IconMessage2 size={20} />} title="Send us a message" text="We reply by email" />
        </div>

        <div className="support-layout">
          <div>
            {topics.map((topic) => (
              <div key={topic.title} className="support-topic">
                <Title order={2} fz={20} mb="sm">{topic.title}</Title>
                <Accordion variant="separated" radius="md" chevronPosition="right">
                  {topic.questions.map((item) => (
                    <Accordion.Item key={item.q} value={item.q}>
                      <Accordion.Control><Text fw={600} size="sm">{item.q}</Text></Accordion.Control>
                      <Accordion.Panel><Text size="sm" c="dimmed" lh={1.65}>{item.a}</Text></Accordion.Panel>
                    </Accordion.Item>
                  ))}
                </Accordion>
              </div>
            ))}
          </div>

          <aside>
            <Paper className="panel support-contact" radius="lg" p="lg">
              <Text fw={700} size="lg">Still need help?</Text>
              <Text size="sm" c="dimmed" mt={4} mb="md">
                Have your booking reference and the phone number you booked with ready.
              </Text>
              {company.phone && (
                <a className="support-channel" href={`tel:${company.phone.replace(/\s/g, '')}`}>
                  <IconPhone size={18} /><span><small>Call us</small>{company.phone}</span>
                </a>
              )}
              {company.email && (
                <a className="support-channel" href={`mailto:${company.email}`}>
                  <IconMail size={18} /><span><small>Email us</small>{company.email}</span>
                </a>
              )}
              {company.supportHours && <Text size="xs" c="dimmed" mt="sm">{company.supportHours}</Text>}
              <Button mt="md" fullWidth radius="xl" color="teal" component={Link} to="/contact" rightSection={<IconArrowRight size={16} />}>
                Send a message
              </Button>
            </Paper>
          </aside>
        </div>
      </section>
    </PublicPage>
  )
}

function QuickLink({ to, icon, title, text }: { to: string; icon: ReactNode; title: string; text: string }) {
  return (
    <Link to={to} className="support-quick-link">
      <span className="manage-help-icon">{icon}</span>
      <span><b>{title}</b><small>{text}</small></span>
      <IconArrowRight size={18} className="support-quick-arrow" />
    </Link>
  )
}
