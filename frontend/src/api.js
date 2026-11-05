// Thin wrapper around fetch. The backend returns errors as { "error": "..." }.
async function request(path, options = {}) {
  const res = await fetch(`/api/bookings${path}`, {
    headers: { 'Content-Type': 'application/json' },
    ...options,
  })
  const body = await res.json().catch(() => null)
  if (!res.ok) {
    throw new Error(body?.error ?? `Request failed (${res.status})`)
  }
  return body
}

export function listBookings({ status, page }) {
  const params = new URLSearchParams({ page, size: 10, sort: 'id,desc' })
  if (status) params.set('status', status)
  return request(`?${params}`)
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

// Fake payment provider: waits 1 second, then succeeds 70% of the time.
// Resolves to true (paid) or false (declined).
export function simulatePayment() {
  return new Promise((resolve) => {
    setTimeout(() => resolve(Math.random() < 0.7), 1000)
  })
}
