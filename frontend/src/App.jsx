import { useEffect, useState } from 'react'
import { listBookings, createBooking, confirmBooking, cancelBooking, simulatePayment } from './api.js'

const emptyForm = { userId: '', propertyId: '', checkInDate: '', checkOutDate: '' }

export default function App() {
  const [bookings, setBookings] = useState([])
  const [page, setPage] = useState(0)
  const [totalPages, setTotalPages] = useState(0)
  const [status, setStatus] = useState('')
  const [form, setForm] = useState(emptyForm)
  const [error, setError] = useState('')
  const [message, setMessage] = useState('')
  const [payingId, setPayingId] = useState(null)

  async function load() {
    try {
      const data = await listBookings({ status, page })
      setBookings(data.content)
      setTotalPages(data.page?.totalPages ?? data.totalPages ?? 0)
    } catch (e) {
      setError(e.message)
    }
  }

  useEffect(() => {
    load()
  }, [status, page])

  // Runs an API call, shows its result or error, then refreshes the list.
  async function run(action, successText) {
    setError('')
    setMessage('')
    try {
      await action()
      setMessage(successText)
      await load()
    } catch (e) {
      setError(e.message)
    }
  }

  // Simulates paying for a pending booking, then tells the backend the result:
  // success -> confirm, failure -> cancel (frees the dates for others).
  async function pay(id) {
    setError('')
    setMessage('')
    setPayingId(id)
    try {
      const paid = await simulatePayment()
      if (paid) {
        await confirmBooking(id)
        setMessage(`Payment succeeded: booking ${id} confirmed`)
      } else {
        await cancelBooking(id)
        setError(`Payment failed: booking ${id} cancelled`)
      }
    } catch (e) {
      // Backend rejected the confirm/cancel, e.g. 409 if the booking changed meanwhile.
      setError(e.message)
    } finally {
      setPayingId(null)
      await load()
    }
  }

  function handleSubmit(e) {
    e.preventDefault()
    run(async () => {
      await createBooking({
        userId: Number(form.userId),
        propertyId: Number(form.propertyId),
        checkInDate: form.checkInDate,
        checkOutDate: form.checkOutDate,
      })
      setForm(emptyForm)
    }, 'Booking created')
  }

  const update = (field) => (e) => setForm({ ...form, [field]: e.target.value })

  return (
    <main>
      <h1>Bookings</h1>

      <section>
        <h2>New booking</h2>
        <form onSubmit={handleSubmit}>
          <label>User ID <input type="number" min="1" value={form.userId} onChange={update('userId')} required /></label>
          <label>Property ID <input type="number" min="1" value={form.propertyId} onChange={update('propertyId')} required /></label>
          <label>Check-in <input type="date" value={form.checkInDate} onChange={update('checkInDate')} required /></label>
          <label>Check-out <input type="date" value={form.checkOutDate} onChange={update('checkOutDate')} required /></label>
          <button type="submit">Create</button>
        </form>
      </section>

      {error && <p className="error">{error}</p>}
      {message && <p className="success">{message}</p>}

      <section>
        <h2>All bookings</h2>
        <label>
          Status{' '}
          <select value={status} onChange={(e) => { setStatus(e.target.value); setPage(0) }}>
            <option value="">All</option>
            <option value="PENDING">Pending</option>
            <option value="CONFIRMED">Confirmed</option>
            <option value="CANCELLED">Cancelled</option>
          </select>
        </label>

        <table>
          <thead>
            <tr>
              <th>ID</th><th>Customer</th><th>Property</th><th>Check-in</th>
              <th>Check-out</th><th>Nights</th><th>Status</th><th>Actions</th>
            </tr>
          </thead>
          <tbody>
            {bookings.length === 0 && (
              <tr><td colSpan="8">No bookings found</td></tr>
            )}
            {bookings.map((b) => (
              <tr key={b.id}>
                <td>{b.id}</td>
                <td>{b.customerName}</td>
                <td>{b.propertyName}</td>
                <td>{b.checkInDate}</td>
                <td>{b.checkOutDate}</td>
                <td>{b.numberOfNights}</td>
                <td><span className={`status ${b.status.toLowerCase()}`}>{b.status}</span></td>
                <td>
                  {b.status === 'PENDING' && (
                    <button disabled={payingId === b.id} onClick={() => pay(b.id)}>
                      {payingId === b.id ? 'Processing…' : 'Pay'}
                    </button>
                  )}
                  {b.status !== 'CANCELLED' && (
                    <button onClick={() => run(() => cancelBooking(b.id), `Booking ${b.id} cancelled`)}>Cancel</button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>

        <div className="pager">
          <button disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
          <span>Page {totalPages === 0 ? 0 : page + 1} of {totalPages}</span>
          <button disabled={page + 1 >= totalPages} onClick={() => setPage(page + 1)}>Next</button>
        </div>
      </section>
    </main>
  )
}
