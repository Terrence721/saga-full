package com.example.saga.gateway.filter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpResponse;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Unit coverage for {@link InMemoryRateLimitingWebFilter}, which until now was only ever exercised
 * incidentally - the gateway integration tests boot it with the default 1000 requests/minute limit,
 * so every request they make took the allowed path and the throttle itself never fired.
 *
 * <p>The two branches that needed their own tests are the {@code !allowed} rejection (HTTP 429 with
 * the downstream chain skipped) and the null-remote-address fallback. Each test builds its own filter
 * so its window map is isolated from every other test's.
 */
class InMemoryRateLimitingWebFilterTest {

    private WebFilterChain filterChain;

    @BeforeEach
    void setUp() {
        this.filterChain = mock(WebFilterChain.class);
        when(filterChain.filter(any(ServerWebExchange.class))).thenReturn(Mono.empty());
    }

    private static MockServerWebExchange exchangeFrom(String clientIp) {
        return MockServerWebExchange.from(
                MockServerHttpRequest.get("/orders").remoteAddress(new InetSocketAddress(clientIp, 51321)).build());
    }

    /**
     * The branch the integration tests could never reach: a client that goes past
     * requests-per-minute gets a 429 straight from the response, and the downstream chain is
     * skipped - the request never reaches the route, the circuit breaker or the JWT guard.
     */
    @Test
    void filter_shouldThrottleWith429AndSkipChain_whenClientExceedsItsWindow() {
        InMemoryRateLimitingWebFilter filter = new InMemoryRateLimitingWebFilter(2);

        for (int attempt = 1; attempt <= 2; attempt++) {
            MockServerWebExchange exchange = exchangeFrom("203.0.113.7");

            StepVerifier.create(filter.filter(exchange, filterChain)).verifyComplete();

            MockServerHttpResponse response = exchange.getResponse();
            assertNotEquals(HttpStatus.TOO_MANY_REQUESTS, response.getStatusCode(),
                    "request " + attempt + " of 2 is inside the limit");
            verify(filterChain).filter(exchange);
        }

        MockServerWebExchange throttled = exchangeFrom("203.0.113.7");

        StepVerifier.create(filter.filter(throttled, filterChain)).verifyComplete();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, throttled.getResponse().getStatusCode());
        // The chain was called for the two accepted requests and for no third one.
        verify(filterChain, times(2)).filter(any(ServerWebExchange.class));
    }

    /**
     * Two things the fallback has to get right, neither of which the allowed path proves: a request
     * with no remote address must not throw while being keyed, and every unidentified client has to
     * land in the <em>same</em> "unknown" window - otherwise an anonymous caller could bypass the
     * limit simply by presenting no address. The precondition assert pins down that the mock really
     * does leave the address unset, so this test cannot silently drift onto the known-address path.
     */
    @Test
    void filter_shouldShareOneWindowBetweenClientsWithNoRemoteAddress_whenAddressIsAbsent() {
        InMemoryRateLimitingWebFilter filter = new InMemoryRateLimitingWebFilter(1);

        MockServerWebExchange first = MockServerWebExchange.from(MockServerHttpRequest.get("/orders").build());
        assertNull(first.getRequest().getRemoteAddress(), "expected an address-less request to key as unknown");

        StepVerifier.create(filter.filter(first, filterChain)).verifyComplete();
        assertNotEquals(HttpStatus.TOO_MANY_REQUESTS, first.getResponse().getStatusCode());
        verify(filterChain).filter(first);

        MockServerWebExchange second = MockServerWebExchange.from(MockServerHttpRequest.get("/orders").build());

        StepVerifier.create(filter.filter(second, filterChain)).verifyComplete();

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, second.getResponse().getStatusCode());
        verify(filterChain, times(1)).filter(any(ServerWebExchange.class));
    }

    /**
     * Counting is per client, so exhausting one address cannot throttle another. Without this the
     * two requests above would pass just as well against a single global window.
     */
    @Test
    void filter_shouldKeepWindowsSeparatePerClient_whenDistinctAddressesExhaustIndependently() {
        InMemoryRateLimitingWebFilter filter = new InMemoryRateLimitingWebFilter(1);

        MockServerWebExchange exhausted = exchangeFrom("198.51.100.4");
        StepVerifier.create(filter.filter(exhausted, filterChain)).verifyComplete();

        MockServerWebExchange throttledCopy = exchangeFrom("198.51.100.4");
        StepVerifier.create(filter.filter(throttledCopy, filterChain)).verifyComplete();
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, throttledCopy.getResponse().getStatusCode());

        MockServerWebExchange otherClient = exchangeFrom("192.0.2.60");
        StepVerifier.create(filter.filter(otherClient, filterChain)).verifyComplete();
        assertNotEquals(HttpStatus.TOO_MANY_REQUESTS, otherClient.getResponse().getStatusCode(),
                "a different address has its own window");
        verify(filterChain, times(2)).filter(any(ServerWebExchange.class));
    }

    /**
     * The rollover branch: a window that has aged past a minute is supposed to reopen with a fresh
     * count, otherwise a client that once went over the limit would stay throttled forever.
     *
     * <p>The filter reads {@code Instant.now()} directly and offers no clock to inject, so the
     * window is aged the only honest way left - by moving the very timestamp the rollover check
     * reads. The assertions then check the observable consequences: the request is accepted again,
     * the counter came back to zero before this request made it one, and the new window is a
     * window of its own size rather than the leftover of the old one.
     */
    @Test
    void filter_shouldReopenTheWindow_whenAMinuteHasPassedSinceItOpened() throws Exception {
        InMemoryRateLimitingWebFilter filter = new InMemoryRateLimitingWebFilter(1);
        String client = "198.51.100.99";

        MockServerWebExchange inside = exchangeFrom(client);
        StepVerifier.create(filter.filter(inside, filterChain)).verifyComplete();
        assertNotEquals(HttpStatus.TOO_MANY_REQUESTS, inside.getResponse().getStatusCode());

        MockServerWebExchange exhausted = exchangeFrom(client);
        StepVerifier.create(filter.filter(exhausted, filterChain)).verifyComplete();
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, exhausted.getResponse().getStatusCode(),
                "the window is still full while it is young");

        Object window = windowOf(filter, client);
        Field startField = fieldOf(window, "start");
        Instant aged = Instant.now().minus(Duration.ofMinutes(2));
        startField.set(window, aged);

        MockServerWebExchange afterRollover = exchangeFrom(client);
        StepVerifier.create(filter.filter(afterRollover, filterChain)).verifyComplete();
        assertNotEquals(HttpStatus.TOO_MANY_REQUESTS, afterRollover.getResponse().getStatusCode(),
                "an aged window accepts again");

        // Both halves of the rollover ran: the start moved to the present, and the count was zeroed
        // before this request incremented it, so it reads 1 and not 3.
        Instant restarted = (Instant) startField.get(window);
        assertTrue(restarted.isAfter(aged), "the rollover moved the window start forward");
        assertTrue(Duration.between(restarted, Instant.now()).abs().toSeconds() < 10,
                "the new window starts now, not at the aged timestamp");
        AtomicInteger count = (AtomicInteger) fieldOf(window, "count").get(window);
        assertEquals(1, count.get(), "the count was reset before the accepted request incremented it");

        MockServerWebExchange throttledAgain = exchangeFrom(client);
        StepVerifier.create(filter.filter(throttledAgain, filterChain)).verifyComplete();
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, throttledAgain.getResponse().getStatusCode(),
                "the reopened window carries its own limit of one");

        verify(filterChain, times(2)).filter(any(ServerWebExchange.class));
    }

    private static Object windowOf(InMemoryRateLimitingWebFilter filter, String client) throws Exception {
        Field windowsField = InMemoryRateLimitingWebFilter.class.getDeclaredField("windows");
        windowsField.setAccessible(true);
        Object window = ((Map<?, ?>) windowsField.get(filter)).get(client);
        assertNotNull(window, "the filter should already have opened a window for " + client);
        return window;
    }

    private static Field fieldOf(Object window, String name) throws Exception {
        Field field = window.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /**
     * Order matters as much as the throttle here: the filter has to run ahead of the route and the
     * JWT guard so an over-limit caller is rejected before any of them does work.
     */
    @Test
    void getOrder_shouldRunAheadOfTheRouteAndGuards() {
        InMemoryRateLimitingWebFilter filter = new InMemoryRateLimitingWebFilter(1000);

        assertEquals(Ordered.HIGHEST_PRECEDENCE + 10, filter.getOrder());
    }
}
