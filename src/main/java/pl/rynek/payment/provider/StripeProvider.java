package pl.rynek.payment.provider;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import pl.rynek.payment.payments.PaymentRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Stripe (klucz {@code sk_test_...} to tryb testowy bez prawdziwych pieniędzy). Karta, BLIK i przelew (Przelewy24) idą przez
 * stronę Stripe Checkout: kupujący opłaca ją u Stripe, a wynik przychodzi webhookiem ({@code POST /payments/webhooks/stripe},
 * {@link StripeWebhook}). Dane kart nie przechodzą przez Rynek. Zwroty to {@code POST /v1/refunds} na płatność Stripe zapisaną
 * przy webhooku. Wypłaty dla sprzedawców zostają symulowane, bo prawdziwe wymagają kont Stripe Connect sprzedawców.
 */
@Component
@ConditionalOnExpression(ProviderSelection.STRIPE_ON)
public class StripeProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(StripeProvider.class);
    public static final String NAME = "stripe";
    /** Najkrótsza ważność sesji Checkout, jaką przyjmuje Stripe, to 30 minut (zamówienie wygasa po 30 min). */
    private static final long SESSION_MINUTES = 31;

    private final RestClient http;
    private final ObjectMapper json;
    private final PaymentRepository payments;
    private final Clock clock;
    private final Duration transferTime;

    public StripeProvider(@Value("${rynek.payments.stripe.secret-key:}") String secretKey,
                          @Value("${rynek.payments.stripe.base-url:https://api.stripe.com}") String baseUrl,
                          @Value("${rynek.payouts.sandbox-transfer-time:1d}") Duration transferTime,
                          PaymentRepository payments, Clock clock, ObjectMapper json) {
        if (secretKey.isBlank()) {
            throw new IllegalStateException("PAYMENT_PROVIDER=stripe wymaga STRIPE_SECRET_KEY (klucz sk_test_... z panelu Stripe).");
        }
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory();
        requests.setReadTimeout(Duration.ofSeconds(15));
        this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(requests)
                .defaultHeader("Authorization", "Bearer " + secretKey).build();
        this.json = json;
        this.payments = payments;
        this.clock = clock;
        this.transferTime = transferTime;
    }

    @Override
    public String name() {
        return NAME;
    }

    /** Adres Checkout powstaje dopiero w {@link #start}, więc przed jego zapisaniem nie ma dokąd przekierować. */
    @Override
    public String redirectUrl(UUID paymentId) {
        return null;
    }

    @Override
    public boolean blikInApp() {
        return false;
    }

    @Override
    public String start(StartRequest request) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("mode", "payment");
        // Od API 2026-09-30 Stripe nie przyjmuje payment_method_types w Checkout Sessions.
        form.add("allowed_payment_method_types[0]", stripeMethod(request.method()));
        form.add("line_items[0][quantity]", "1");
        form.add("line_items[0][price_data][currency]", "pln");
        form.add("line_items[0][price_data][unit_amount]", Long.toString(request.amount()));
        form.add("line_items[0][price_data][product_data][name]", request.description());
        form.add("client_reference_id", request.paymentId().toString());
        form.add("metadata[paymentId]", request.paymentId().toString());
        form.add("payment_intent_data[metadata][paymentId]", request.paymentId().toString());
        form.add("success_url", request.returnUrl());
        form.add("cancel_url", request.returnUrl());
        form.add("locale", "pl");
        form.add("expires_at", Long.toString(clock.instant().plus(Duration.ofMinutes(SESSION_MINUTES)).getEpochSecond()));
        JsonNode session = post("/v1/checkout/sessions", form, "payment-start-" + request.paymentId());
        String url = session.path("url").asText("");
        if (url.isBlank()) {
            throw new IllegalStateException("Stripe nie zwrócił adresu płatności.");
        }
        return url;
    }

    @Override
    public boolean authorizeBlik(UUID paymentId, long amount, String code) {
        // BLIK przechodzi przez stronę Stripe (blikInApp() == false), więc kodu w Rynku nikt nie wpisuje.
        return false;
    }

    /**
     * Idempotency-Key z id płatności, zwróconej już kwoty i nowej kwoty: ponowienie tego samego zwrotu po awarii nie zwróci
     * pieniędzy drugi raz, a kolejny, inny zwrot dostaje nowy klucz.
     */
    @Override
    public void refund(UUID paymentId, long amount) {
        var payment = payments.findById(paymentId).orElseThrow(() -> new IllegalStateException("Nie ma płatności " + paymentId));
        if (payment.getProviderRef() == null) {
            throw new IllegalStateException("Płatność " + paymentId + " nie ma identyfikatora płatności Stripe, więc nie można jej zwrócić.");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("payment_intent", payment.getProviderRef());
        form.add("amount", Long.toString(amount));
        form.add("metadata[paymentId]", paymentId.toString());
        post("/v1/refunds", form, "refund-" + paymentId + "-" + payment.getRefundedAmount() + "-" + amount);
    }

    @Override
    public void transfer(UUID payoutId, String iban, long amount) {
        log.info("Wypłata {} jest symulowana (prawdziwe wypłaty wymagają Stripe Connect)", payoutId);
    }

    @Override
    public boolean transferArrived(UUID payoutId, Instant orderedAt, Instant now) {
        return !orderedAt.plus(transferTime).isAfter(now);
    }

    static String stripeMethod(String method) {
        return switch (method) {
            case "BLIK" -> "blik";
            case "TRANSFER" -> "p24";
            default -> "card";
        };
    }

    private JsonNode post(String path, MultiValueMap<String, String> form, String idempotencyKey) {
        try {
            return http.post().uri(path).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .header("Idempotency-Key", idempotencyKey).body(form).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw new IllegalStateException("Stripe odrzucił żądanie " + path + ": " + errorMessage(e), e);
        }
    }

    private String errorMessage(RestClientResponseException e) {
        try {
            return json.readTree(e.getResponseBodyAsString()).path("error").path("message").asText(e.getStatusText());
        } catch (RuntimeException parse) {
            return e.getStatusText();
        }
    }
}
