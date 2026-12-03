package com.transithub.shared.payment;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The test provider (R3-1): behaves like mobile money without moving money, so online
 * booking can be built and demonstrated before a provider contract exists. The payer's
 * number decides the outcome, after a short delay as if the payer were approving on
 * their phone:
 * <ul>
 *   <li>ending in 8: declined (as if the payer refused, or had too little money);</li>
 *   <li>ending in 9: never answers (as if the prompt was ignored);</li>
 *   <li>anything else: confirmed.</li>
 * </ul>
 * Everything needed to answer is inside the provider reference, so it survives a restart.
 * Only on where settings name it ({@code transithub.payments.provider: simulated}, development
 * and tests), and it refuses to start under a production profile (AC-R3-SEC-05).
 */
@Component
@ConditionalOnProperty(name = "transithub.payments.provider", havingValue = "simulated")
class SimulatedMobileMoney implements MobileMoneyCollections {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Clock clock;
    private final Duration delay;

    SimulatedMobileMoney(Clock clock, @Value("${transithub.payments.simulated.delay-seconds:6}") int delaySeconds,
                         Environment environment) {
        if (environment.matchesProfiles("prod | production")) {
            throw new IllegalStateException("The test payment provider must never run in production.");
        }
        this.clock = clock;
        this.delay = Duration.ofSeconds(delaySeconds);
    }

    @Override
    public String name() {
        return "SIMULATED";
    }

    @Override
    public String requestCollection(Network network, String payerPhone, long amountNgwee, String ourReference, Payee payee) {
        char last = payerPhone.charAt(payerPhone.length() - 1);
        String reference = "SIM-%d-%c-%d-%06d".formatted(clock.millis(), last, amountNgwee, RANDOM.nextInt(1_000_000));
        requests.put(ourReference, reference);
        return reference;
    }

    /**
     * Requests made since this process started (enough for development and tests). After a
     * restart it forgets them, so it can wrongly say "no such request"; a real adapter asks
     * the provider.
     */
    private final java.util.Map<String, String> requests = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public java.util.Optional<String> findRequest(String ourReference) {
        return java.util.Optional.ofNullable(requests.get(ourReference));
    }

    @Override
    public Status status(String providerReference) {
        String[] parts = providerReference.split("-");
        if (parts.length != 5 || !"SIM".equals(parts[0])) {
            return new Status(State.DECLINED, 0, null, "Unknown payment request.");
        }
        Instant requested = Instant.ofEpochMilli(Long.parseLong(parts[1]));
        char outcome = parts[2].charAt(0);
        long amount = Long.parseLong(parts[3]);
        if (outcome == '9' || clock.instant().isBefore(requested.plus(delay))) {
            return new Status(State.PENDING, amount, null, null);
        }
        if (outcome == '8') {
            return new Status(State.DECLINED, amount, null, "The payment was not approved on the phone.");
        }
        return new Status(State.CONFIRMED, amount, "SIMTX" + parts[1] + parts[4], null);
    }
}
