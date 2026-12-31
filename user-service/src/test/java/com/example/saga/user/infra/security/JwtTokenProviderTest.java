package com.example.saga.user.infra.security;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.example.saga.user.domain.User;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenProviderTest {

    private User sampleUser() {
        return User.builder()
                .id(UUID.randomUUID())
                .email("user@example.com")
                .active(true)
                .build();
    }

    private String mintToken(String secret, String issuer, long expirationMs, User user) {
        Date now = new Date();
        return JWT.create()
                .withIssuer(issuer)
                .withSubject(user.getEmail())
                .withClaim("user-id", user.getId().toString())
                .withIssuedAt(now)
                .withExpiresAt(new Date(now.getTime() + expirationMs))
                .sign(Algorithm.HMAC256(secret));
    }

    @Test
    void validTokenVerifiesSuccessfullyWithMatchingClaims() {
        String secret = "test-secret";
        String issuer = "saga-test-issuer";
        long expirationMs = 3_600_000L;
        JwtTokenProvider provider = new JwtTokenProvider(secret, issuer, "");
        User user = sampleUser();

        String token = mintToken(secret, issuer, expirationMs, user);
        Optional<DecodedJWT> decoded = provider.verifyToken(token);

        assertThat(decoded).isPresent();
        assertThat(decoded.get().getSubject()).isEqualTo(user.getEmail());
        assertThat(decoded.get().getClaim("user-id").asString()).isEqualTo(user.getId().toString());
        assertThat(decoded.get().getIssuer()).isEqualTo("saga-test-issuer");
    }

    @Test
    void verifyTokenReturnsEmptyForTamperedSignature() {
        String issuer = "saga-test-issuer";
        long expirationMs = 3_600_000L;
        JwtTokenProvider verifyingProvider = new JwtTokenProvider("wrong-secret", issuer, "");
        User user = sampleUser();

        String token = mintToken("correct-secret", issuer, expirationMs, user);

        assertThat(verifyingProvider.verifyToken(token)).isEmpty();
    }

    @Test
    void verifyTokenReturnsEmptyForWrongIssuer() {
        String sharedSecret = "shared-secret";
        long expirationMs = 3_600_000L;
        JwtTokenProvider verifyingProvider = new JwtTokenProvider(sharedSecret, "issuer-b", "");
        User user = sampleUser();

        String token = mintToken(sharedSecret, "issuer-a", expirationMs, user);

        assertThat(verifyingProvider.verifyToken(token)).isEmpty();
    }

    @Test
    void verifyTokenReturnsEmptyForExpiredToken() {
        String secret = "test-secret";
        String issuer = "saga-test-issuer";
        long expirationMs = -60_000L;
        JwtTokenProvider provider = new JwtTokenProvider(secret, issuer, "");
        User user = sampleUser();

        String token = mintToken(secret, issuer, expirationMs, user);

        assertThat(provider.verifyToken(token)).isEmpty();
    }

    @Test
    void verifyTokenReturnsEmptyForMalformedToken() {
        JwtTokenProvider provider = new JwtTokenProvider("test-secret", "saga-test-issuer", "");

        assertThat(provider.verifyToken("not-a-real-jwt")).isEmpty();
    }

    /**
     * The graceful-rotation path: every earlier test constructs the provider with an empty
     * previous-secrets string, so only one verifier is ever built and the catch-and-try-the-next
     * loop never runs more than once. This is the case rotation exists for - a token minted under
     * the key that was just retired still has to verify, and it verifies on the *second* verifier,
     * which only happens if the first one's failure was caught rather than propagated.
     */
    @Test
    void verifyTokenAcceptsTokenSignedWithTheRetiredSecret_whenPreviousSecretsAreConfigured() {
        String issuer = "saga-test-issuer";
        String currentSecret = "rotation-current-secret-8f21ac";
        String retiredSecret = "rotation-retired-secret-4be07d";
        JwtTokenProvider provider = new JwtTokenProvider(currentSecret, issuer, retiredSecret);
        User user = sampleUser();

        String tokenFromRetiredKey = mintToken(retiredSecret, issuer, 3_600_000L, user);
        Optional<DecodedJWT> decoded = provider.verifyToken(tokenFromRetiredKey);

        assertThat(decoded).isPresent();
        assertThat(decoded.get().getSubject()).isEqualTo(user.getEmail());
        assertThat(decoded.get().getClaim("user-id").asString()).isEqualTo(user.getId().toString());
    }

    /**
     * A rotation window has to serve both keys at once: tokens minted before the swap and tokens
     * minted after it. Asserting on the subject of each rules out the degenerate reading that only
     * the last configured secret was actually registered.
     */
    @Test
    void verifyTokenAcceptsTokensFromEveryConfiguredSecret_duringARotationWindow() {
        String issuer = "saga-test-issuer";
        String currentSecret = "window-current-secret-1a9c33";
        String previousOne = "window-previous-secret-7d4e02";
        String previousTwo = "window-oldest-secret-5c8b6f";
        JwtTokenProvider provider = new JwtTokenProvider(currentSecret, issuer, previousOne + "," + previousTwo);
        User user = sampleUser();

        for (String secret : List.of(currentSecret, previousOne, previousTwo)) {
            String token = mintToken(secret, issuer, 3_600_000L, user);

            assertThat(provider.verifyToken(token))
                    .as("token signed with %s must still verify", secret)
                    .isPresent();
        }
    }

    /**
     * Blank entries in the list are dropped before validation, which is what keeps a trailing comma
     * or a padded list from tripping the guard below - so this doubles as proof of the filtering.
     * The trimming is observable too: each token is minted with the trimmed value, so a provider
     * that stored the padded value instead would fail to verify it.
     */
    @Test
    void constructorTrimsPreviousSecretsAndIgnoresBlankEntries_whenListIsSloppilyWritten() {
        String issuer = "saga-test-issuer";
        String first = "sloppy-first-secret-2e6a19";
        String second = "sloppy-second-secret-9b3d74";
        JwtTokenProvider provider = new JwtTokenProvider(
                "sloppy-current-secret-0c5f81", issuer, "  " + first + " ,  , " + second + " ,");
        User user = sampleUser();

        assertThat(provider.verifyToken(mintToken(first, issuer, 3_600_000L, user))).isPresent();
        assertThat(provider.verifyToken(mintToken(second, issuer, 3_600_000L, user))).isPresent();
    }

    /**
     * The guard applies to retired keys as well as the live one: a placeholder sneaking into the
     * rotation list must fail at startup, not quietly become a key anyone can verify a forged token
     * against.
     */
    @Test
    void constructorRejectsInsecurePreviousSecret_whenRotationListCarriesAPlaceholder() {
        assertThatThrownBy(() -> new JwtTokenProvider(
                "guarded-current-secret-3f70ba", "saga-test-issuer", "guarded-previous-secret-6a1ce4,CHANGEME"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("real secret store");
    }

    /**
     * Graceful rotation widens the set of keys that verify - it must not widen the set of tokens
     * that verify. With three verifiers configured, a token signed by none of them still has to
     * fall out of the loop as empty.
     */
    @Test
    void verifyTokenReturnsEmpty_whenNoConfiguredSecretMatchesTheSignature() {
        String issuer = "saga-test-issuer";
        JwtTokenProvider provider = new JwtTokenProvider(
                "unrelated-current-secret-b70d25", issuer, "unrelated-previous-secret-e249af");
        User user = sampleUser();

        String token = mintToken("unrelated-forged-secret-cc8130", issuer, 3_600_000L, user);

        assertThat(provider.verifyToken(token)).isEmpty();
    }

    /**
     * A blank current secret is the realistic misconfiguration - an application profile that sets
     * app.jwt.secret= and nothing else. It has to fail at startup rather than become a key anyone
     * can forge a token against, which the INSECURE_SECRETS guard alone would not catch: an
     * empty string is blank before it is ever listed.
     */
    @Test
    void constructorRejectsBlankCurrentSecret_whenThePropertyIsSetButEmpty() {
        assertThatThrownBy(() -> new JwtTokenProvider("", "saga-test-issuer", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("real secret store");
    }

    /**
     * The placeholder rule is a substring match, not an equality match, so a secret that merely
     * carries the word is rejected too. Without this the guard could be read as blocking only the
     * exact "CHANGEME" value, and "prod-CHANGEME-backup" would sail through as a real key.
     */
    @Test
    void constructorRejectsAnySecretContainingThePlaceholder_whenItIsNotThePlaceholderExactly() {
        assertThatThrownBy(() -> new JwtTokenProvider(
                "prod-CHANGEME-backup-2f84", "saga-test-issuer", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("real secret store");
    }

    /**
     * A null secret is the shape the loop guard is written for. Spring can never hand one here - a
     * missing app.jwt.secret fails property resolution before this constructor runs, and
     * app.jwt.previous-secrets has a "" default - so this can only be reached by constructing the
     * provider directly, which is exactly how every test in this file (and
     * UserGrpcServiceImplTest) builds one. The point is that the null check runs first: the loop
     * rejects the secret instead of dereferencing it and turning a configuration mistake into an
     * NullPointerException from inside a bean constructor.
     */
    @Test
    void constructorRejectsNullSecret_beforeItDereferencesIt() {
        assertThatThrownBy(() -> new JwtTokenProvider(null, "saga-test-issuer", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("real secret store");
    }

    /**
     * The other side of the previous-secrets guard: an explicit null means "no rotation configured",
     * not an empty list to stream over. The provider still has to come up with exactly the one
     * verifier it can build from the live key, so a token signed with that key verifies and a token
     * signed with anything else does not.
     */
    @Test
    void constructorTreatsNullPreviousSecretsAsNoRotationConfigured() {
        String issuer = "saga-test-issuer";
        String currentSecret = "null-list-current-secret-6d18f3";
        JwtTokenProvider provider = new JwtTokenProvider(currentSecret, issuer, null);
        User user = sampleUser();

        assertThat(provider.verifyToken(mintToken(currentSecret, issuer, 3_600_000L, user))).isPresent();
        assertThat(provider.verifyToken(mintToken("null-list-other-secret-60ba94", issuer, 3_600_000L, user)))
                .isEmpty();
    }
}