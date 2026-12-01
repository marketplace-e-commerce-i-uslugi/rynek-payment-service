package pl.rynek.payment.provider;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Webhook Stripe: weryfikacja nagłówka {@code Stripe-Signature} ({@code t=<czas>,v1=<HMAC-SHA256 z "czas.treść">}, klucz to
 * {@code whsec_...} z panelu Stripe) i zamiana zdarzeń Checkout na wynik płatności. Zdarzenia spoza listy są pomijane
 * (odpowiedź 204), bo Stripe ponawia webhook, dopóki nie dostanie 2xx.
 */
@Component
@ConditionalOnExpression(ProviderSelection.STRIPE_ON)
public class StripeWebhook {

    public static final String HEADER = "Stripe-Signature";
    /** Starszych podpisów nie przyjmujemy (ochrona przed odtworzeniem przechwyconego żądania). */
    static final Duration TOLERANCE = Duration.ofMinutes(5);

    /** Wynik płatności: {@code providerRef} to identyfikator płatności Stripe (potrzebny do zwrotów), może być pusty. */
    public record Outcome(UUID paymentId, boolean succeeded, String providerRef) {
    }

    private final byte[] secret;

    public StripeWebhook(@Value("${rynek.payments.stripe.webhook-secret:}") String secret) {
        if (secret.isBlank()) {
            throw new IllegalStateException("Stripe wymaga STRIPE_WEBHOOK_SECRET (klucz whsec_... endpointu webhooka w panelu Stripe).");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    public boolean valid(String payload, String header, Instant now) {
        if (header == null || payload == null) {
            return false;
        }
        long timestamp = -1;
        List<String> signatures = new ArrayList<>();
        for (String part : header.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) {
                continue;
            }
            if (kv[0].equals("t")) {
                try {
                    timestamp = Long.parseLong(kv[1]);
                } catch (NumberFormatException e) {
                    return false;
                }
            } else if (kv[0].equals("v1")) {
                signatures.add(kv[1]);
            }
        }
        if (timestamp < 0 || signatures.isEmpty()
                || Duration.between(Instant.ofEpochSecond(timestamp), now).abs().compareTo(TOLERANCE) > 0) {
            return false;
        }
        byte[] expected = sign(timestamp + "." + payload).getBytes(StandardCharsets.US_ASCII);
        return signatures.stream().anyMatch(s -> MessageDigest.isEqual(expected, s.toLowerCase().getBytes(StandardCharsets.US_ASCII)));
    }

    /** Podpis jak u Stripe (do testów i symulowania webhooka). */
    public String sign(String signedPayload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(signedPayload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("Brak HMAC-SHA256", e);
        }
    }

    /**
     * {@code checkout.session.completed} z {@code payment_status=paid} i {@code async_payment_succeeded} to sukces;
     * {@code async_payment_failed} i {@code expired} to porażka. Karta jest opłacona od razu, a BLIK i Przelewy24 mogą
     * zakończyć się później ({@code payment_status=unpaid}), więc samo „completed” bez „paid” czeka na kolejne zdarzenie.
     */
    public Optional<Outcome> outcome(JsonNode event) {
        String type = event.path("type").asText("");
        JsonNode session = event.path("data").path("object");
        boolean succeeded;
        switch (type) {
            case "checkout.session.completed" -> {
                if (!"paid".equals(session.path("payment_status").asText())) {
                    return Optional.empty();
                }
                succeeded = true;
            }
            case "checkout.session.async_payment_succeeded" -> succeeded = true;
            case "checkout.session.async_payment_failed", "checkout.session.expired" -> succeeded = false;
            default -> {
                return Optional.empty();
            }
        }
        UUID paymentId;
        try {
            paymentId = UUID.fromString(session.path("client_reference_id").asText(""));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        String intent = session.path("payment_intent").asText("");
        return Optional.of(new Outcome(paymentId, succeeded, intent.isBlank() ? null : intent));
    }
}
