package com.transithub.shared.payment;

import org.jspecify.annotations.Nullable;

/**
 * Collecting money from a passenger's mobile-money wallet (R-21, R3-1): MTN MoMo and
 * Airtel Money first, and Zamtel Money (R3-15). TransitHub asks the provider to send the payer a prompt, then asks
 * the provider how it went until the answer is final. An answer is only believed when it
 * comes from the provider itself and matches the amount asked for (AC-R3-PAY-02).
 *
 * <p>Implementations are adapters: a test provider now, and a real provider (MTN, Airtel
 * or a Zambian aggregator) once a contract exists. The money goes to the bus company's own
 * verified account (BP-03 K); settlement belongs to BP-09.
 */
public interface MobileMoneyCollections {

    enum Network { MTN_MOMO, AIRTEL_MONEY, ZAMTEL_MONEY }

    enum State { PENDING, CONFIRMED, DECLINED }

    /** What the provider says about a collection. */
    record Status(State state, long amountNgwee, @Nullable String transactionId, @Nullable String reason) {
    }

    /**
     * Where the money must go: the bus company's verified payout account (BP-03 K). Always
     * taken from TransitHub's own records at the moment of the request, never from anything a
     * passenger or browser sends (AC-R3-SEC-01). A real adapter sends it to the provider as
     * the payee or settlement account.
     */
    record Payee(java.util.UUID payoutAccountId, String method, String accountNumber, String holderName) {
    }

    /** The adapter's name, stored with each payment (for example {@code SIMULATED}). */
    String name();

    /**
     * Asks the provider to prompt the payer.
     *
     * @param ourReference a unique reference of ours (the payment id), sent along for reconciliation
     * @param payee        the company's verified payout account
     * @return the provider's reference for this collection, used to ask for its status
     */
    String requestCollection(Network network, String payerPhone, long amountNgwee, String ourReference, Payee payee);

    /** How the collection stands now. PENDING is never treated as paid (BP-03 D). */
    Status status(String providerReference);

    /**
     * Finds a request by our own reference, when we don't know whether it reached the provider
     * (the call failed or timed out, or its answer was never saved).
     *
     * <p>Every adapter must answer this from the provider itself: TransitHub tells a passenger
     * "nothing was charged" only on an empty answer, so empty must mean the provider has
     * <em>no such request</em>. If the provider can't be asked (it is down, or the call timed
     * out), throw: TransitHub then keeps the payment open and asks again, rather than risk
     * money arriving with no record to match it (AC-R3-PAY-03). A provider that can't search
     * by our reference can't be plugged in until that is solved.
     */
    java.util.Optional<String> findRequest(String ourReference);
}
