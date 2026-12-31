package com.example.saga.gateway.filter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.Date;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import com.auth0.jwt.algorithms.Algorithm;

import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class RoleAuthorizationGatewayFilterFactoryTest {

    private final String currentSecret = "9f8c3b7e2d6a4f1c9b0e7d5a3c2f1e6b7a8c9d0e1f2a3b4c5d6e7f8091a2b3c4";
    private final String issuer = "saga-ecosystem-auth";

    private RoleAuthorizationGatewayFilterFactory filterFactory;
    private GatewayFilterChain filterChain;
    private ArgumentCaptor<ServerWebExchange> exchangeCaptor;

    @BeforeEach
    void setUp() {
        this.filterFactory = new RoleAuthorizationGatewayFilterFactory(currentSecret, issuer, "");
        this.filterChain = mock(GatewayFilterChain.class);
        this.exchangeCaptor = ArgumentCaptor.forClass(ServerWebExchange.class);

        when(filterChain.filter(any(ServerWebExchange.class))).thenReturn(Mono.empty());
    }

    private String validToken(String... claims) {
        JWTCreator.Builder jwt = JWT.create()
                .withIssuer(issuer)
                .withSubject("alex@example.com")
                .withIssuedAt(new Date())
                .withExpiresAt(new Date(System.currentTimeMillis() + 60000));
        for (int i = 0; i < claims.length; i += 2) {
            jwt = jwt.withClaim(claims[i], claims[i + 1]);
        }
        return jwt.sign(Algorithm.HMAC256(currentSecret));
    }

    @Test
    void apply_ShouldForwardRequest_WhenTokenIsValidAndNoRolesAreRequired() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken())
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        GatewayFilter filter = filterFactory.apply(new RoleAuthorizationGatewayFilterFactory.Config());

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        verify(filterChain).filter(exchangeCaptor.capture());
        assertSame(exchange, exchangeCaptor.getValue());
    }

    @Test
    void apply_ShouldForwardRequest_WhenRolesClaimGrantsAnyRequiredRole() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken("roles", "CUSTOMER, OPERATOR"))
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        RoleAuthorizationGatewayFilterFactory.Config config = new RoleAuthorizationGatewayFilterFactory.Config();
        config.setRoles("OPERATOR");
        GatewayFilter filter = filterFactory.apply(config);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        verify(filterChain).filter(any(ServerWebExchange.class));
    }

    @Test
    void apply_ShouldEmitForbidden_WhenGrantedRolesDoNotIncludeAnyRequiredRole() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken("roles", "CUSTOMER"))
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        RoleAuthorizationGatewayFilterFactory.Config config = new RoleAuthorizationGatewayFilterFactory.Config();
        config.setRoles("ADMIN,OPERATOR");
        GatewayFilter filter = filterFactory.apply(config);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .expectErrorMatches(ex -> ex instanceof ResponseStatusException status
                        && HttpStatus.FORBIDDEN.equals(status.getStatusCode())
                        && "Insufficient role".equals(status.getReason()))
                .verify();

        verifyNoInteractions(filterChain);
    }

    @Test
    void apply_ShouldEmitForbidden_WhenTokenHasNoRoleClaimsButRolesAreRequired() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken())
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        RoleAuthorizationGatewayFilterFactory.Config config = new RoleAuthorizationGatewayFilterFactory.Config();
        config.setRoles("ADMIN");
        GatewayFilter filter = filterFactory.apply(config);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .expectErrorMatches(ex -> ex instanceof ResponseStatusException status
                        && HttpStatus.FORBIDDEN.equals(status.getStatusCode()))
                .verify();

        verifyNoInteractions(filterChain);
    }

    @Test
    void apply_ShouldEmitUnauthorized_WhenAuthorizationHeaderIsMissing() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/orders").build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        GatewayFilter filter = filterFactory.apply(new RoleAuthorizationGatewayFilterFactory.Config());

        StepVerifier.create(filter.filter(exchange, filterChain))
                .expectErrorMatches(ex -> ex instanceof ResponseStatusException status
                        && HttpStatus.UNAUTHORIZED.equals(status.getStatusCode())
                        && "Missing bearer token".equals(status.getReason()))
                .verify();

        verifyNoInteractions(filterChain);
    }

    @Test
    void apply_ShouldEmitUnauthorized_WhenAuthorizationHeaderIsNotBearerScheme() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/orders")
                .header(HttpHeaders.AUTHORIZATION, "Basic not-a-bearer")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        GatewayFilter filter = filterFactory.apply(new RoleAuthorizationGatewayFilterFactory.Config());

        StepVerifier.create(filter.filter(exchange, filterChain))
                .expectErrorMatches(ex -> ex instanceof ResponseStatusException status
                        && HttpStatus.UNAUTHORIZED.equals(status.getStatusCode())
                        && "Missing bearer token".equals(status.getReason()))
                .verify();

        verifyNoInteractions(filterChain);
    }

    @Test
    void apply_ShouldEmitUnauthorized_WhenTokenIsSignedWithAnUnknownSecret() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken())
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        // A factory that knows neither the secret the token was signed with nor any rotation of it.
        RoleAuthorizationGatewayFilterFactory unknownFactory =
                new RoleAuthorizationGatewayFilterFactory("unknown-secret", issuer, "another-unknown-secret");
        GatewayFilter filter = unknownFactory.apply(new RoleAuthorizationGatewayFilterFactory.Config());

        StepVerifier.create(filter.filter(exchange, filterChain))
                .expectErrorMatches(ex -> ex instanceof ResponseStatusException status
                        && HttpStatus.UNAUTHORIZED.equals(status.getStatusCode())
                        && "Invalid token".equals(status.getReason()))
                .verify();

        verifyNoInteractions(filterChain);
    }

    @Test
    void apply_ShouldForwardRequest_WhenTokenWasSignedWithARotatedPreviousSecret() {
        String previousSecrets = "first-rotated-secret,second-rotated-secret, ";
        RoleAuthorizationGatewayFilterFactory rotatingFactory =
                new RoleAuthorizationGatewayFilterFactory(currentSecret, issuer, previousSecrets);
        GatewayFilter filter = rotatingFactory.apply(new RoleAuthorizationGatewayFilterFactory.Config());

        String rotatedToken = JWT.create()
                .withIssuer(issuer)
                .withSubject("alex@example.com")
                .withIssuedAt(new Date())
                .withExpiresAt(new Date(System.currentTimeMillis() + 60000))
                .sign(Algorithm.HMAC256("second-rotated-secret"));

        MockServerHttpRequest request = MockServerHttpRequest.post("/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + rotatedToken)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        verify(filterChain).filter(any(ServerWebExchange.class));
    }

    @Test
    void apply_ShouldForwardRequest_WhenScopeClaimGrantsTheRequiredRole() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken("scope", "read orders"))
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        RoleAuthorizationGatewayFilterFactory.Config config = new RoleAuthorizationGatewayFilterFactory.Config();
        config.setRoles("orders");
        GatewayFilter filter = filterFactory.apply(config);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        verify(filterChain).filter(any(ServerWebExchange.class));
    }

    @Test
    void apply_ShouldForwardRequest_WhenConfigRolesIsExplicitlyNull() {
        MockServerHttpRequest request = MockServerHttpRequest.post("/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken())
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        RoleAuthorizationGatewayFilterFactory.Config config = new RoleAuthorizationGatewayFilterFactory.Config();
        config.setRoles(null);
        GatewayFilter filter = filterFactory.apply(config);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        verify(filterChain).filter(any(ServerWebExchange.class));
    }
}
