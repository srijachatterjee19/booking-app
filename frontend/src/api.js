// Thin wrapper around fetch. The backend returns errors as { "error": "..." }.
async function call(url, options = {}) {
  const res = await fetch(url, {
    headers: { 'Content-Type': 'application/json' },
    ...options,
  })
  const body = await res.json().catch(() => null)
  if (!res.ok) {
    throw new Error(body?.error ?? `Request failed (${res.status})`)
  }
  return body
}

const request = (path, options) => call(`/api/bookings${path}`, options)

// Guests for the user switcher, and properties for the property picker.
export const listUsers = () => call('/api/users')
export const listProperties = () => call('/api/properties')

export function listBookings({ status, userId, page = 0, size = 10 }) {
  const params = new URLSearchParams({ page, size, sort: 'id,desc' })
  if (status) params.set('status', status)
  if (userId) params.set('userId', userId)
  return request(`?${params}`)
}

export const getBooking = (id) => request(`/${id}`)

// Is this property free for these dates? Uses the backend's cached availability check.
export function checkAvailability(propertyId, checkIn, checkOut) {
  const params = new URLSearchParams({ checkIn, checkOut })
  return call(`/api/properties/${propertyId}/availability?${params}`)
}

export function createBooking(booking) {
  return request('', { method: 'POST', body: JSON.stringify(booking) })
}

export function confirmBooking(id) {
  return request(`/${id}/confirm`, { method: 'POST' })
}

export function cancelBooking(id) {
  return request(`/${id}/cancel`, { method: 'PATCH' })
}

// Fake payment provider for the demo checkout: takes a moment, then approves any card
// except the test card ending in 0002, which is declined.
export const DECLINED_TEST_CARD = '4000 0000 0000 0002'
export function simulatePayment(cardNumber = '') {
  const declined = cardNumber.replace(/\D/g, '').endsWith('0002')
  return new Promise((resolve) => {
    setTimeout(() => resolve(!declined), 1500)
  })
}
