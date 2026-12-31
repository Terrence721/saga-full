package com.example.saga.gateway.filter;

import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;

import java.util.List;

@Component
public class SecurityHeadersWebFilter implements WebFilter, Ordered {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        // Spring Framework 7 dropped HttpHeaders' MultiValueMap<String,String> supertype,
        // so the inherited default addIfAbsent(K,V) is gone; putIfAbsent(name, List) is
        // the equivalent on 7.0.10 and keeps the same "do not overwrite a route-supplied
        // header" semantics these guards depend on.
        HttpHeaders headers = exchange.getResponse().getHeaders();
        headers.putIfAbsent("X-Content-Type-Options", List.of("nosniff"));
        headers.putIfAbsent("X-Frame-Options", List.of("DENY"));
        headers.putIfAbsent("Referrer-Policy", List.of("no-referrer"));
        headers.putIfAbsent("X-XSS-Protection", List.of("0"));
        headers.putIfAbsent("Permissions-Policy", List.of("geolocation=(), microphone=(), camera=()"));
        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
