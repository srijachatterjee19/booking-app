package com.example.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Business counters for bookings.
 *
 * <ul>
 *   <li>{@code booking.changes{change=created|cancelled|confirmed}}: booking changes that
 *       committed. Counted after commit, so a change that rolls back is not counted.</li>
 *   <li>{@code booking.rejections{reason=unavailable|invalid_state|concurrent_modification}}:
 *       booking requests refused because of the booking's state or a conflicting request.</li>
 * </ul>
 */
@Component
public class BookingMetrics {

    private final Counter created;
    private final Counter cancelled;
    private final Counter confirmed;

    private final Counter rejectedUnavailable;
    private final Counter rejectedInvalidState;
    private final Counter rejectedConcurrentModification;

    public BookingMetrics(MeterRegistry meterRegistry) {
        this.created = changeCounter(meterRegistry, "created");
        this.cancelled = changeCounter(meterRegistry, "cancelled");
        this.confirmed = changeCounter(meterRegistry, "confirmed");

        this.rejectedUnavailable = rejectionCounter(meterRegistry, "unavailable");
        this.rejectedInvalidState = rejectionCounter(meterRegistry, "invalid_state");
        this.rejectedConcurrentModification = rejectionCounter(meterRegistry, "concurrent_modification");
    }

    private static Counter changeCounter(MeterRegistry meterRegistry, String change) {
        return Counter.builder("booking.changes")
                .description("Booking changes that committed, by kind of change")
                .tag("change", change)
                .register(meterRegistry);
    }

    private static Counter rejectionCounter(MeterRegistry meterRegistry, String reason) {
        return Counter.builder("booking.rejections")
                .description("Booking requests refused, by reason")
                .tag("reason", reason)
                .register(meterRegistry);
    }

    public void bookingCreated() {
        incrementAfterCommit(created);
    }

    public void bookingCancelled() {
        incrementAfterCommit(cancelled);
    }

    public void bookingConfirmed() {
        incrementAfterCommit(confirmed);
    }

    /** Requested dates overlap an active booking. */
    public void rejectedUnavailable() {
        rejectedUnavailable.increment();
    }

    /** The booking's status does not allow the change, e.g. cancelling twice. */
    public void rejectedInvalidState() {
        rejectedInvalidState.increment();
    }

    /** Another request changed the same booking first (optimistic locking). */
    public void rejectedConcurrentModification() {
        rejectedConcurrentModification.increment();
    }

    // Inside a transaction, count only once it commits. Outside one (e.g. unit
    // tests calling the service directly), count straight away.
    private static void incrementAfterCommit(Counter counter) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    counter.increment();
                }
            });
        } else {
            counter.increment();
        }
    }
}
