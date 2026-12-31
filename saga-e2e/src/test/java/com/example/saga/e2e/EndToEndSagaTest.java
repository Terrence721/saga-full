package com.example.saga.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import com.example.saga.order.domain.Order;
import com.example.saga.order.domain.OrderStatus;
import com.example.saga.order.dto.CreateOrderRequest;
import com.example.saga.payment.domain.Payment;
import com.example.saga.payment.domain.PaymentStatus;
import com.example.saga.reservation.domain.Reservation;
import com.example.saga.reservation.domain.ReservationStatus;
import com.example.saga.restaurant.domain.RestaurantTicket;
import com.example.saga.restaurant.domain.RestaurantTicketStatus;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Closes the end-to-end testing gap: the full distributed saga, order → payment → restaurant →
 * reservation, plus cross-service compensation on a rejected step, exercised as a system against a
 * single embedded KRaft broker.
 *
 * <p>Both scenarios drive the production entry point — {@code OrderService.createOrder} — and then
 * only inspect state. No service is faked: each saga step is performed by a real {@code @Scheduled}
 * outbox poller publishing to a real broker and a real {@code @KafkaListener} consuming it. A row
 * therefore only appears when its event actually crossed the broker, which is exactly what the
 * assertions check.
 */
class EndToEndSagaTest {

    private static SagaHarness harness;

    @BeforeAll
    static void bootSaga() {
        harness = SagaHarness.start();
    }

    @AfterAll
    static void shutDownSaga() {
        if (harness != null) {
            harness.close();
        }
    }

    @Test
    @DisplayName("happy path: every saga step completes and the order closes")
    void sagaCompletesEveryStepAndClosesTheOrder() {
        UUID orderId = startOrder("MARGHERITA", 1, new BigDecimal("8.50"));

        // The saga walks all four services in sequence. Each assertion waits for its step so the
        // test cannot race a consumer that has not yet committed its row.
        assertTrue(await(() -> statusOf(harness.orderFor(orderId), Order::getStatus) == OrderStatus.SUCCESS),
                () -> "order should have closed as SUCCESS, but the saga is still in: " + harness.snapshot(orderId));
        assertTrue(await(() -> statusOf(harness.paymentFor(orderId), Payment::getStatus) == PaymentStatus.APPROVED),
                () -> "payment should be APPROVED, but the saga is still in: " + harness.snapshot(orderId));
        assertTrue(await(() -> statusOf(harness.ticketFor(orderId), RestaurantTicket::getStatus) == RestaurantTicketStatus.PREPARING),
                () -> "restaurant ticket should be PREPARING, but the saga is still in: " + harness.snapshot(orderId));
        assertTrue(await(() -> statusOf(harness.reservationFor(orderId), Reservation::getStatus) == ReservationStatus.CONFIRMED),
                () -> "reservation should be CONFIRMED, but the saga is still in: " + harness.snapshot(orderId));
        // Allocation decrements the item that was stocked for the saga to run on.
        assertThat(harness.stockOf("MARGHERITA")).as("MARGHERITA stock is decremented by the allocation").isZero();
        // A closed saga has published every event it produced; none may be left sitting in an outbox.
        assertThat(harness.outboxDepths().values()).as("every outbox must be drained after a closed saga")
                .allSatisfy(depth -> assertThat(depth).isZero());
    }

    @Test
    @DisplayName("compensation: a rejected restaurant step rolls payment and order back")
    void rejectedStepCompensatesPaymentAndCancelsOrder() {
        // TRUFFLE has one in stock; ordering two must make the restaurant step fail.
        UUID orderId = startOrder("TRUFFLE", 2, new BigDecimal("28.00"));

        assertTrue(await(() -> statusOf(harness.paymentFor(orderId), Payment::getStatus) == PaymentStatus.REFUNDED),
                () -> "payment should be refunded after the rejected step, but the saga is still in: "
                        + harness.snapshot(orderId));
        assertTrue(await(() -> statusOf(harness.orderFor(orderId), Order::getStatus) == OrderStatus.CANCELLED),
                () -> "order should be cancelled after the rejected step, but the saga is still in: "
                        + harness.snapshot(orderId));
        assertTrue(await(() -> statusOf(harness.ticketFor(orderId), RestaurantTicket::getStatus) == RestaurantTicketStatus.REJECTED),
                () -> "restaurant ticket should be REJECTED, but the saga is still in: " + harness.snapshot(orderId));
        // The reservation step is never reached after a rejected restaurant step, so it has no row.
        assertThat(harness.reservationFor(orderId))
                .as("no reservation row may exist after the restaurant step is rejected")
                .isEmpty();
        assertThat(harness.stockOf("TRUFFLE"))
                .as("a rejected step must not leave inventory allocated")
                .isEqualTo(1);
        assertThat(harness.outboxDepths().values()).as("every outbox must be drained after a compensated saga")
                .allSatisfy(depth -> assertThat(depth).isZero());
    }

    // ------------------------------------------------------------------ helpers

    private UUID startOrder(String itemCode, int quantity, BigDecimal totalAmount) {
        UUID customerId = UUID.randomUUID();
        Order order = harness.orders().createOrder(new CreateOrderRequest(
                customerId, itemCode, quantity, totalAmount));
        assertThat(order).as("createOrder must persist a PENDING order").isNotNull();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        return order.getId();
    }

    /**
     * Bounded wait for a saga step. The outbox poller fires every 100ms and each hop is a broker
     * round-trip, so a step that will complete does so within a few seconds; the 45s ceiling is
     * headroom, and tripping it fails the test with the live saga state rather than a bare timeout.
     */
    private static boolean await(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 45_000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            sleep(200);
        }
        return false;
    }

    private static <T> Object statusOf(Optional<T> entity, Function<T, ?> status) {
        return entity.map(status).orElse(null);
    }

    private static void sleep(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the saga to settle", e);
        }
    }
}
