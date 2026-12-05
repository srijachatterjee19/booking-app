import { useEffect, useMemo, useRef, useState } from 'react'
import {
  listBookings, listUsers, listProperties, getBooking, checkAvailability,
  createBooking, confirmBooking, cancelBooking, simulatePayment, DECLINED_TEST_CARD,
} from './api.js'

const USER_KEY = 'haven-user-id'

/*
 * Pages live in the URL hash so refresh and the back button work:
 *   #/                                   home: where + dates
 *   #/search?checkIn=…&checkOut=…&where=  properties free on those dates
 *   #/checkout/12                        dummy payment for booking 12
 *   #/confirmed/12                       booking 12 is confirmed
 *   #/trips                              your trips
 */
function parseRoute() {
  const raw = window.location.hash.replace(/^#/, '') || '/'
  const [path, query = ''] = raw.split('?')
  const params = Object.fromEntries(new URLSearchParams(query))
  const parts = path.split('/').filter(Boolean)
  if (parts[0] === 'search') return { page: 'search', params }
  if (parts[0] === 'checkout' && parts[1]) return { page: 'checkout', id: Number(parts[1]) }
  if (parts[0] === 'confirmed' && parts[1]) return { page: 'confirmed', id: Number(parts[1]) }
  if (parts[0] === 'trips') return { page: 'trips' }
  return { page: 'home' }
}

function useRoute() {
  const [route, setRoute] = useState(parseRoute)
  useEffect(() => {
    const onHash = () => { setRoute(parseRoute()); window.scrollTo(0, 0) }
    window.addEventListener('hashchange', onHash)
    return () => window.removeEventListener('hashchange', onHash)
  }, [])
  return route
}

const navigate = (hash) => { window.location.hash = hash }
const searchHash = ({ checkIn, checkOut, where }) => `#/search?${new URLSearchParams({ checkIn, checkOut, ...(where ? { where } : {}) })}`

// Today's date as YYYY-MM-DD in local time, for the date pickers' minimum.
function todayIso() {
  const d = new Date()
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

function nightsBetween(a, b) {
  if (!a || !b) return 0
  const [y1, m1, d1] = a.split('-').map(Number)
  const [y2, m2, d2] = b.split('-').map(Number)
  return Math.round((Date.UTC(y2, m2 - 1, d2) - Date.UTC(y1, m1 - 1, d1)) / 86_400_000)
}

const money = (n) => new Intl.NumberFormat('en-GB', { style: 'currency', currency: 'GBP', maximumFractionDigits: 0 }).format(Number(n) || 0)

export default function App() {
  const route = useRoute()
  const [users, setUsers] = useState([])
  const [userId, setUserId] = useState(() => Number(localStorage.getItem(USER_KEY)) || null)
  const [properties, setProperties] = useState([])
  const [loadError, setLoadError] = useState('')

  const user = users.find((u) => u.id === userId) ?? null

  // Guests and properties, once. Falls back to the first guest if the saved one is gone.
  useEffect(() => {
    Promise.all([listUsers(), listProperties()])
      .then(([us, ps]) => {
        setUsers(us)
        setProperties(ps)
        setUserId((id) => (us.some((u) => u.id === id) ? id : us[0]?.id ?? null))
      })
      .catch((e) => setLoadError(e.message))
  }, [])

  function switchUser(id) {
    setUserId(id)
    localStorage.setItem(USER_KEY, String(id))
  }

  const page = route.page
  return (
    <>
      <header className="topbar">
        <div className="topbar-inner">
          <a className="brand" href="#/">
            <HouseIcon />
            <span>Haven Stays</span>
          </a>
          <div className="topbar-right">
            <nav className="topnav">
              <a href="#/" className={page === 'trips' ? '' : 'active'}>Stays</a>
              <a href="#/trips" className={page === 'trips' ? 'active' : ''}>My trips</a>
            </nav>
            <ProfileMenu users={users} user={user} onSwitch={switchUser} />
          </div>
        </div>
      </header>

      {loadError && <main><p className="toast error">{loadError}</p></main>}

      {page === 'home' && <HomePage properties={properties} />}
      {page === 'search' && <SearchPage params={route.params} properties={properties} user={user} />}
      {page === 'checkout' && <CheckoutPage id={route.id} properties={properties} user={user} />}
      {page === 'confirmed' && <ConfirmedPage id={route.id} properties={properties} />}
      {page === 'trips' && <TripsPage user={user} properties={properties} />}
    </>
  )
}

/* ───────────── 1. Home: where and when ───────────── */

function SearchBar({ properties, initial = {}, compact = false }) {
  const [where, setWhere] = useState(initial.where ?? '')
  const [checkIn, setCheckIn] = useState(initial.checkIn ?? '')
  const [checkOut, setCheckOut] = useState(initial.checkOut ?? '')
  const places = useMemo(() => [...new Set(properties.map((p) => p.location))].sort(), [properties])

  function submit(e) {
    e.preventDefault()
    navigate(searchHash({ checkIn, checkOut, where }))
  }

  return (
    <form className={compact ? 'search compact' : 'search'} onSubmit={submit}>
      <label className="field field-wide">
        <span>Where</span>
        <select value={where} onChange={(e) => setWhere(e.target.value)}>
          <option value="">Anywhere</option>
          {places.map((p) => <option key={p} value={p}>{p}</option>)}
        </select>
      </label>
      <label className="field">
        <span>Check-in</span>
        <input type="date" value={checkIn} min={todayIso()} onChange={(e) => {
          setCheckIn(e.target.value)
          if (checkOut && e.target.value >= checkOut) setCheckOut('')
        }} required />
      </label>
      <label className="field">
        <span>Check-out</span>
        <input type="date" value={checkOut} min={checkIn || todayIso()} onChange={(e) => setCheckOut(e.target.value)} required />
      </label>
      <button type="submit" className="btn-primary">
        <SearchIcon /> Search
      </button>
    </form>
  )
}

function HomePage({ properties }) {
  return (
    <section className="hero">
      <div className="hero-inner">
        <h1>Stays you’ll still be talking about next year.</h1>
        <p>Rooftop lofts, lakeside cottages and Highland cabins, ready for your dates.</p>
        <SearchBar properties={properties} />
      </div>
    </section>
  )
}

/* ───────────── 2. Results: what is free on those dates ───────────── */

function SearchPage({ params, properties, user }) {
  const { checkIn = '', checkOut = '', where = '' } = params
  const nights = nightsBetween(checkIn, checkOut)
  const valid = checkIn && checkOut && nights > 0
  const [state, setState] = useState({ loading: true, available: [], taken: 0, error: '' })
  const [reserving, setReserving] = useState(null)
  const [error, setError] = useState('')

  const candidates = useMemo(() => properties.filter((p) => !where || p.location === where), [properties, where])

  useEffect(() => {
    if (!valid || properties.length === 0) return
    let live = true
    setState((s) => ({ ...s, loading: true, error: '' }))
    Promise.all(candidates.map((p) => checkAvailability(p.id, checkIn, checkOut).then((a) => ({ p, ok: a.available }))))
      .then((rows) => {
        if (!live) return
        setState({ loading: false, available: rows.filter((r) => r.ok).map((r) => r.p), taken: rows.filter((r) => !r.ok).length, error: '' })
      })
      .catch((e) => live && setState({ loading: false, available: [], taken: 0, error: e.message }))
    return () => { live = false }
  }, [checkIn, checkOut, where, properties])

  async function reserve(p) {
    setError('')
    setReserving(p.id)
    try {
      const booking = await createBooking({ userId: user.id, propertyId: p.id, checkInDate: checkIn, checkOutDate: checkOut })
      navigate(`#/checkout/${booking.id}`)
    } catch (e) {
      // e.g. someone else booked it a moment ago (409): show it and refresh the list.
      setError(e.message)
      setReserving(null)
    }
  }

  return (
    <main>
      <div className="results-bar">
        <SearchBar properties={properties} initial={params} compact key={`${checkIn}|${checkOut}|${where}`} />
      </div>
      <Steps current={1} />

      {!valid ? (
        <p className="toast error">Choose a check-in date and a later check-out date.</p>
      ) : (
        <>
          <div className="results-head">
            <h2>{state.loading ? 'Searching…' : `${state.available.length} ${state.available.length === 1 ? 'stay' : 'stays'} available`}{where ? ` in ${where}` : ''}</h2>
            <p className="muted">
              {formatDate(checkIn)} – {formatDate(checkOut)} · {nights} {nights === 1 ? 'night' : 'nights'}
              {!state.loading && state.taken > 0 && ` · ${state.taken} already booked for these dates`}
            </p>
          </div>

          {error && <p className="toast error">{error}</p>}
          {state.error && <p className="toast error">{state.error}</p>}

          {!state.loading && state.available.length === 0 && !state.error && (
            <div className="empty">
              <HouseIcon />
              <p>Nothing free for these dates. Try other dates{where ? ' or anywhere' : ''}.</p>
            </div>
          )}

          <div className="grid">
            {state.available.map((p) => (
              <article key={p.id} className="card">
                <div className="card-photo" style={{ background: photoGradient(p.name) }}>
                  <PropertyPhoto name={p.name} />
                </div>
                <div className="card-body">
                  <h3>{p.name}</h3>
                  <Location place={p.location} />
                  <p className="price"><strong>{money(p.nightlyRate)}</strong> night</p>
                  <p className="muted">{money(p.nightlyRate * nights)} total for {nights} {nights === 1 ? 'night' : 'nights'}</p>
                  <div className="card-actions">
                    <button className="btn-primary wide" disabled={!user || reserving !== null} onClick={() => reserve(p)}>
                      {reserving === p.id ? 'Reserving…' : 'Reserve'}
                    </button>
                  </div>
                </div>
              </article>
            ))}
          </div>
        </>
      )}
    </main>
  )
}

/* ───────────── 3. Checkout: a pretend card payment ───────────── */

function useBooking(id) {
  const [booking, setBooking] = useState(null)
  const [error, setError] = useState('')
  useEffect(() => {
    let live = true
    setBooking(null)
    getBooking(id).then((b) => live && setBooking(b)).catch((e) => live && setError(e.message))
    return () => { live = false }
  }, [id])
  return [booking, error, setBooking]
}

function BookingSummary({ booking, properties }) {
  const p = properties.find((x) => x.name === booking.propertyName)
  return (
    <aside className="summary">
      <div className="summary-photo" style={{ background: photoGradient(booking.propertyName) }}>
        <PropertyPhoto name={booking.propertyName} />
      </div>
      <div className="summary-body">
        <h3>{booking.propertyName}</h3>
        {p && <Location place={p.location} />}
        <dl>
          <div><dt>Dates</dt><dd>{formatDate(booking.checkInDate)} – {formatDate(booking.checkOutDate)}</dd></div>
          <div><dt>Guest</dt><dd>{booking.customerName}</dd></div>
          {p && <div><dt>{money(p.nightlyRate)} × {booking.numberOfNights} {booking.numberOfNights === 1 ? 'night' : 'nights'}</dt><dd>{money(p.nightlyRate * booking.numberOfNights)}</dd></div>}
        </dl>
        {p && <div className="summary-total"><span>Total</span><strong>{money(p.nightlyRate * booking.numberOfNights)}</strong></div>}
        <p className="ref">Booking #{booking.id}</p>
      </div>
    </aside>
  )
}

function CheckoutPage({ id, properties, user }) {
  const [booking, loadError] = useBooking(id)
  const [card, setCard] = useState({ name: '', number: '4242 4242 4242 4242', expiry: '12/29', cvc: '123' })
  const [paying, setPaying] = useState(false)
  const [error, setError] = useState('')

  useEffect(() => {
    if (booking && !card.name) setCard((c) => ({ ...c, name: booking.customerName }))
  }, [booking])

  // Already paid or cancelled: nothing to pay here.
  useEffect(() => {
    if (booking?.status === 'CONFIRMED') navigate(`#/confirmed/${booking.id}`)
  }, [booking])

  const set = (k) => (e) => setCard({ ...card, [k]: e.target.value })

  async function pay(e) {
    e.preventDefault()
    setError('')
    setPaying(true)
    try {
      const ok = await simulatePayment(card.number)
      if (!ok) {
        // Declined: the booking stays reserved, so another card can be tried.
        setError('Your card was declined. Try a different card.')
        return
      }
      await confirmBooking(id)
      navigate(`#/confirmed/${id}`)
    } catch (e) {
      // e.g. 409 if the booking changed meanwhile.
      setError(e.message)
    } finally {
      setPaying(false)
    }
  }

  async function giveUp() {
    try {
      await cancelBooking(id)
    } finally {
      navigate('#/')
    }
  }

  if (loadError) return <main><p className="toast error">{loadError}</p></main>
  if (!booking) return <main><p className="muted">Loading…</p></main>
  if (booking.status === 'CANCELLED') {
    return (
      <main className="narrow">
        <h1 className="page-title">This reservation was cancelled</h1>
        <p className="muted">Booking #{booking.id} can no longer be paid for.</p>
        <a className="btn-primary link-btn" href="#/">Search again</a>
      </main>
    )
  }

  return (
    <main>
      <button type="button" className="back" onClick={() => history.back()}>‹ Back</button>
      <h1 className="page-title">Confirm and pay</h1>
      <Steps current={2} />
      <div className="checkout">
        <form className="pay-form" onSubmit={pay}>
          <h2>Pay with card</h2>
          <p className="demo-note">
            Demo payment, nothing is charged. Any card works; use <code>{DECLINED_TEST_CARD}</code> to see a declined card.
          </p>
          <label className="input-field">
            <span>Name on card</span>
            <input value={card.name} onChange={set('name')} autoComplete="off" required />
          </label>
          <label className="input-field">
            <span>Card number</span>
            <input value={card.number} onChange={set('number')} inputMode="numeric" pattern="[0-9 ]{12,23}" autoComplete="off" required />
          </label>
          <div className="input-row">
            <label className="input-field">
              <span>Expiry</span>
              <input value={card.expiry} onChange={set('expiry')} placeholder="MM/YY" pattern="(0[1-9]|1[0-2])/[0-9]{2}" required />
            </label>
            <label className="input-field">
              <span>CVC</span>
              <input value={card.cvc} onChange={set('cvc')} inputMode="numeric" pattern="[0-9]{3,4}" required />
            </label>
          </div>
          {error && <p className="toast error" role="alert">{error}</p>}
          <button type="submit" className="btn-primary wide big" disabled={paying}>
            {paying ? 'Processing payment…' : `Pay ${(() => { const p = properties.find((x) => x.name === booking.propertyName); return p ? money(p.nightlyRate * booking.numberOfNights) : 'now' })()}`}
          </button>
          <button type="button" className="btn-link" onClick={giveUp} disabled={paying}>Cancel reservation</button>
        </form>
        <BookingSummary booking={booking} properties={properties} />
      </div>
    </main>
  )
}

/* ───────────── 4. Confirmation ───────────── */

function ConfirmedPage({ id, properties }) {
  const [booking, loadError] = useBooking(id)
  if (loadError) return <main><p className="toast error">{loadError}</p></main>
  if (!booking) return <main><p className="muted">Loading…</p></main>
  if (booking.status !== 'CONFIRMED') {
    return (
      <main className="narrow">
        <h1 className="page-title">Booking #{booking.id} isn’t confirmed</h1>
        <p className="muted">It is {(STATUS_LABELS[booking.status] ?? booking.status).toLowerCase()}.</p>
        {booking.status === 'PENDING' && <a className="btn-primary link-btn" href={`#/checkout/${booking.id}`}>Go to payment</a>}
      </main>
    )
  }
  return (
    <main>
      <Steps current={3} />
      <div className="checkout">
        <div className="confirmed-card">
          <div className="confirmed-tick" aria-hidden="true">✓</div>
          <h1 className="page-title">You’re booked!</h1>
          <p className="muted">
            Payment received and booking #{booking.id} is confirmed. Have a great stay at {booking.propertyName}.
          </p>
          <div className="confirmed-actions">
            <a className="btn-primary link-btn" href="#/trips">View my trips</a>
            <a className="btn-ghost link-btn" href="#/">Book another stay</a>
          </div>
        </div>
        <BookingSummary booking={booking} properties={properties} />
      </div>
    </main>
  )
}

function Steps({ current }) {
  const steps = ['Choose a stay', 'Pay', 'Confirmed']
  return (
    <ol className="steps">
      {steps.map((s, i) => (
        <li key={s} className={i + 1 < current ? 'done' : i + 1 === current ? 'current' : ''}>
          <span className="step-dot">{i + 1 < current ? '✓' : i + 1}</span>{s}
        </li>
      ))}
    </ol>
  )
}

/* ───────────── My trips ───────────── */

function TripsPage({ user, properties }) {
  const [status, setStatus] = useState('CONFIRMED')
  const [page, setPage] = useState(0)
  const [bookings, setBookings] = useState([])
  const [totalPages, setTotalPages] = useState(0)
  const [notice, setNotice] = useState(null) // { kind, text }, gone after 10 seconds

  useEffect(() => {
    if (!notice) return
    const t = setTimeout(() => setNotice(null), 10_000)
    return () => clearTimeout(t)
  }, [notice])

  useEffect(() => { setPage(0) }, [user?.id])

  async function load() {
    if (!user) return
    try {
      const data = await listBookings({ status, userId: user.id, page })
      setBookings(data.content)
      setTotalPages(data.page?.totalPages ?? data.totalPages ?? 0)
    } catch (e) {
      setNotice({ kind: 'error', text: e.message })
    }
  }

  useEffect(() => { load() }, [status, page, user?.id])

  async function cancel(id) {
    try {
      await cancelBooking(id)
      setNotice({ kind: 'success', text: `Booking ${id} cancelled` })
    } catch (e) {
      setNotice({ kind: 'error', text: e.message })
    }
    await load()
  }

  const locationOf = (name) => properties.find((p) => p.name === name)?.location

  return (
    <main>
      {notice && <p className={`toast ${notice.kind}`} role={notice.kind === 'error' ? 'alert' : 'status'}>{notice.text}</p>}

      <div className="trips-header">
        <h2>{user ? `${user.name}’s trips` : 'Your trips'}</h2>
        <div className="tabs" role="tablist" aria-label="Trip status">
          {STATUS_TABS.map((t) => (
            <button
              key={t.value}
              role="tab"
              aria-selected={status === t.value}
              className={status === t.value ? 'tab active' : 'tab'}
              onClick={() => { setStatus(t.value); setPage(0) }}
            >
              {t.label}
            </button>
          ))}
        </div>
      </div>

      {bookings.length === 0 && (
        <div className="empty">
          <HouseIcon />
          <p>No {status === 'CONFIRMED' ? 'confirmed' : 'cancelled'} trips</p>
        </div>
      )}

      <div className="grid">
        {bookings.map((b) => <TripCard key={b.id} b={b} location={locationOf(b.propertyName)} onCancel={cancel} />)}
      </div>

      {totalPages > 1 && (
        <div className="pager">
          <button className="btn-ghost" disabled={page === 0} onClick={() => setPage(page - 1)}>‹ Previous</button>
          <span>Page {page + 1} of {totalPages}</span>
          <button className="btn-ghost" disabled={page + 1 >= totalPages} onClick={() => setPage(page + 1)}>Next ›</button>
        </div>
      )}
    </main>
  )
}

function TripCard({ b, location, onCancel }) {
  return (
    <article className="card">
      <div className="card-photo" style={{ background: photoGradient(b.propertyName) }}>
        <PropertyPhoto name={b.propertyName} />
        <span className={`status ${b.status.toLowerCase()}`}>{STATUS_LABELS[b.status] ?? b.status}</span>
      </div>
      <div className="card-body">
        <h3>{b.propertyName}</h3>
        <Location place={location} />
        <p className="dates">
          {formatDate(b.checkInDate)} – {formatDate(b.checkOutDate)}
          <span className="dot">·</span>
          {b.numberOfNights} {b.numberOfNights === 1 ? 'night' : 'nights'}
        </p>
        <p className="ref">Booking #{b.id}</p>

        <div className="card-actions">
          {b.status !== 'CANCELLED' && (
            <button className="btn-ghost btn-sm" onClick={() => onCancel(b.id)}>Cancel booking</button>
          )}
        </div>
      </div>
    </article>
  )
}

function Location({ place }) {
  if (!place) return null
  return (
    <p className="location">
      <svg className="pin" viewBox="0 0 24 24" aria-hidden="true"><path d="M12 22s7-6.2 7-12a7 7 0 1 0-14 0c0 5.8 7 12 7 12z" /><circle cx="12" cy="10" r="2.5" /></svg>
      {place}
    </p>
  )
}

function SearchIcon() {
  return (
    <svg className="search-icon" viewBox="0 0 24 24" aria-hidden="true"><circle cx="11" cy="11" r="7" /><path d="m20 20-3.5-3.5" /></svg>
  )
}

// Top-right profile button: shows who you are and lets you switch to another guest
// (a demo stand-in for signing in; there is no login).
function ProfileMenu({ users, user, onSwitch }) {
  const [open, setOpen] = useState(false)
  const ref = useRef(null)
  useEffect(() => {
    if (!open) return
    const close = (e) => { if (!ref.current?.contains(e.target)) setOpen(false) }
    const esc = (e) => { if (e.key === 'Escape') setOpen(false) }
    document.addEventListener('mousedown', close)
    document.addEventListener('keydown', esc)
    return () => { document.removeEventListener('mousedown', close); document.removeEventListener('keydown', esc) }
  }, [open])

  return (
    <div className="profile" ref={ref}>
      <button type="button" className="profile-btn" aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen(!open)}>
        <Avatar name={user?.name} />
        <span className="profile-name">{user?.name ?? 'Choose user'}</span>
        <svg className="chev" viewBox="0 0 24 24" aria-hidden="true"><path d="m6 9 6 6 6-6" /></svg>
      </button>
      {open && (
        <div className="profile-menu" role="menu" aria-label="Switch user">
          <p className="profile-menu-title">Switch user</p>
          {users.map((u) => (
            <button
              key={u.id}
              type="button"
              role="menuitemradio"
              aria-checked={u.id === user?.id}
              className={u.id === user?.id ? 'profile-item current' : 'profile-item'}
              onClick={() => { onSwitch(u.id); setOpen(false) }}
            >
              <Avatar name={u.name} />
              <span className="profile-item-text">
                <strong>{u.name}</strong>
                <small>{u.email}</small>
              </span>
              {u.id === user?.id && <span className="tick" aria-hidden="true">✓</span>}
            </button>
          ))}
        </div>
      )}
    </div>
  )
}

function Avatar({ name = '' }) {
  return (
    <span className="avatar" style={{ background: photoGradient(name) }} aria-hidden="true">
      {name.trim().charAt(0).toUpperCase() || '?'}
    </span>
  )
}

const STATUS_TABS = [
  { value: 'CONFIRMED', label: 'Confirmed' },
  { value: 'CANCELLED', label: 'Cancelled' },
]

const STATUS_LABELS = { PENDING: 'Awaiting payment', CONFIRMED: 'Confirmed', CANCELLED: 'Cancelled' }

// "2026-12-03" -> "3 Dec 2026" (parsed as a local date, so it never shifts a day).
function formatDate(iso) {
  if (!iso) return ''
  const [y, m, d] = iso.split('-').map(Number)
  return new Date(y, m - 1, d).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' })
}

// Made-up listing photos, one per property (public/properties). Unknown properties,
// or a photo that fails to load, fall back to the house icon on the gradient.
const PHOTOS = {
  'London Apartment': 'london-apartment',
  'Alfama Rooftop Loft': 'alfama-rooftop-loft',
  'Lakeside Stone Cottage': 'lakeside-stone-cottage',
  'Le Marais Studio': 'le-marais-studio',
  'Cliffside Villa with Pool': 'cliffside-villa',
  'Canal House Apartment': 'canal-house-apartment',
  'Highland Timber Cabin': 'highland-timber-cabin',
  'Notting Hill Mews House': 'notting-hill-mews-house',
  'Shoreditch Warehouse Loft': 'shoreditch-warehouse-loft',
  'South Bank Riverside Flat': 'south-bank-riverside-flat',
  'Hampstead Garden Cottage': 'hampstead-garden-cottage',
  'Montmartre Artist Loft': 'montmartre-artist-loft',
  'Saint-Germain Haussmann Apartment': 'saint-germain-haussmann-apartment',
  'Canal Saint-Martin Flat': 'canal-saint-martin-flat',
  'Trastevere Terrace Apartment': 'trastevere-terrace-apartment',
  'Monti Courtyard Townhouse': 'monti-courtyard-townhouse',
  'Taormina Sea-View Villa': 'taormina-sea-view-villa',
  'Ortigia Stone House': 'ortigia-stone-house',
  'Florence Rooftop Flat': 'florence-rooftop-flat',
  'Positano Cliffside Suite': 'positano-cliffside-suite',
}

function PropertyPhoto({ name }) {
  const [broken, setBroken] = useState(false)
  const file = PHOTOS[name]
  if (!file || broken) return <HouseIcon />
  return <img className="card-img" src={`/properties/${file}.jpg`} alt="" loading="lazy" onError={() => setBroken(true)} />
}

// Stand-in for a property photo: a gradient whose colours come from the property name,
// so the same property always gets the same look.
function photoGradient(name = '') {
  let hash = 0
  for (const ch of name) hash = (hash * 31 + ch.charCodeAt(0)) | 0
  const hue = Math.abs(hash) % 360
  return `linear-gradient(135deg, hsl(${hue} 55% 62%), hsl(${(hue + 40) % 360} 60% 42%))`
}

function HouseIcon() {
  return (
    <svg className="house-icon" viewBox="0 0 24 24" aria-hidden="true">
      <path d="M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5v-6h-6v6H4a1 1 0 0 1-1-1z" />
    </svg>
  )
}
