package pl.rynek.payment.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import pl.rynek.payment.payments.Payment;
import pl.rynek.payment.payments.PaymentRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import com.sun.net.httpserver.HttpServer;

/** Stripe sprawdzany na lokalnym serwerze HTTP udającym API Stripe: bez prawdziwego klucza i bez Dockera. */
class StripeTests {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private HttpServer server;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> auth = new AtomicReference<>();
    private final AtomicReference<String> idempotency = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply = "{}";
    private final PaymentRepository payments = mock(PaymentRepository.class);

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            idempotency.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            body.set(URLDecoder.decode(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), StandardCharsets.UTF_8));
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private StripeProvider provider() {
        return new StripeProvider("sk_test_abc", "http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofDays(1), payments, CLOCK, JSON);
    }

    @Test
    void checkoutSessionCarriesAmountMethodAndReturnUrl() {
        reply = "{\"id\":\"cs_test_1\",\"url\":\"https://checkout.stripe.com/c/pay/cs_test_1\"}";
        UUID id = UUID.randomUUID();

        String url = provider().start(new PaymentProvider.StartRequest(id, 38900, "BLIK", "Zamówienie w Rynku", "https://app.example.pl/zamowienie/potwierdzenie?payment=" + id));

        assertThat(url).isEqualTo("https://checkout.stripe.com/c/pay/cs_test_1");
        assertThat(path.get()).isEqualTo("/v1/checkout/sessions");
        assertThat(auth.get()).isEqualTo("Bearer sk_test_abc");
        assertThat(idempotency.get()).isEqualTo("payment-start-" + id);
        assertThat(body.get()).contains("mode=payment").contains("allowed_payment_method_types[0]=blik").doesNotContain("&payment_method_types")
                .contains("line_items[0][price_data][currency]=pln").contains("line_items[0][price_data][unit_amount]=38900")
                .contains("client_reference_id=" + id).contains("success_url=https://app.example.pl/zamowienie/potwierdzenie?payment=" + id)
                .contains("expires_at=" + NOW.plus(Duration.ofMinutes(31)).getEpochSecond());
    }

    @Test
    void methodsMapToStripePaymentMethods() {
        assertThat(StripeProvider.stripeMethod("BLIK")).isEqualTo("blik");
        assertThat(StripeProvider.stripeMethod("TRANSFER")).isEqualTo("p24");
        assertThat(StripeProvider.stripeMethod("CARD")).isEqualTo("card");
    }

    @Test
    void blikGoesThroughStripePage() {
        assertThat(provider().blikInApp()).isFalse();
    }

    @Test
    void stripeErrorIsReportedWithItsMessage() {
        status = 400;
        reply = "{\"error\":{\"message\":\"The payment method type blik is not activated\"}}";

        assertThatThrownBy(() -> provider().start(new PaymentProvider.StartRequest(UUID.randomUUID(), 100, "BLIK", "x", "https://a/b")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("blik is not activated");
    }

    @Test
    void refundUsesStoredPaymentIntentAndStableIdempotencyKey() {
        UUID id = UUID.randomUUID();
        Payment payment = mock(Payment.class);
        when(payment.getProviderRef()).thenReturn("pi_123");
        when(payment.getRefundedAmount()).thenReturn(1000L);
        when(payments.findById(id)).thenReturn(Optional.of(payment));

        provider().refund(id, 2500);

        assertThat(path.get()).isEqualTo("/v1/refunds");
        assertThat(body.get()).contains("payment_intent=pi_123").contains("amount=2500");
        assertThat(idempotency.get()).isEqualTo("refund-" + id + "-1000-2500");
    }

    @Test
    void refundWithoutProviderReferenceFailsInsteadOfPretending() {
        UUID id = UUID.randomUUID();
        Payment payment = mock(Payment.class);
        when(payments.findById(id)).thenReturn(Optional.of(payment));

        assertThatThrownBy(() -> provider().refund(id, 100)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void startRequiresSecretKey() {
        assertThatThrownBy(() -> new StripeProvider("", "http://x", Duration.ofDays(1), payments, CLOCK, JSON))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("STRIPE_SECRET_KEY");
    }

    // ---- webhook ----

    private final StripeWebhook webhook = new StripeWebhook("whsec_test");

    private String header(String payload, Instant at) {
        long t = at.getEpochSecond();
        return "t=" + t + ",v1=" + webhook.sign(t + "." + payload);
    }

    @Test
    void webhookAcceptsValidSignature() {
        assertThat(webhook.valid("{\"a\":1}", header("{\"a\":1}", NOW), NOW)).isTrue();
    }

    @Test
    void webhookRejectsTamperedPayloadWrongSecretOldTimestampAndMissingHeader() {
        String payload = "{\"a\":1}";
        assertThat(webhook.valid("{\"a\":2}", header(payload, NOW), NOW)).isFalse();
        assertThat(new StripeWebhook("whsec_other").valid(payload, header(payload, NOW), NOW)).isFalse();
        assertThat(webhook.valid(payload, header(payload, NOW.minus(Duration.ofMinutes(6))), NOW)).isFalse();
        assertThat(webhook.valid(payload, null, NOW)).isFalse();
        assertThat(webhook.valid(payload, "garbage", NOW)).isFalse();
        assertThat(webhook.valid(payload, "t=abc,v1=00", NOW)).isFalse();
    }

    @Test
    void webhookAcceptsAnyOfSeveralV1Signatures() {
        String payload = "{\"a\":1}";
        long t = NOW.getEpochSecond();
        String header = "t=" + t + ",v1=deadbeef,v1=" + webhook.sign(t + "." + payload);
        assertThat(webhook.valid(payload, header, NOW)).isTrue();
    }

    private JsonNode event(String type, String paymentStatus, String paymentId) {
        return JSON.readTree("""
                {"type":"%s","data":{"object":{"client_reference_id":"%s","payment_status":"%s","payment_intent":"pi_9"}}}
                """.formatted(type, paymentId, paymentStatus));
    }

    @Test
    void paidCheckoutIsSuccessWithPaymentIntent() {
        UUID id = UUID.randomUUID();
        var outcome = webhook.outcome(event("checkout.session.completed", "paid", id.toString())).orElseThrow();
        assertThat(outcome.paymentId()).isEqualTo(id);
        assertThat(outcome.succeeded()).isTrue();
        assertThat(outcome.providerRef()).isEqualTo("pi_9");
    }

    @Test
    void unpaidCompletedCheckoutWaitsForAsyncResult() {
        assertThat(webhook.outcome(event("checkout.session.completed", "unpaid", UUID.randomUUID().toString()))).isEmpty();
    }

    @Test
    void asyncAndExpiredEventsMapToResults() {
        String id = UUID.randomUUID().toString();
        assertThat(webhook.outcome(event("checkout.session.async_payment_succeeded", "paid", id)).orElseThrow().succeeded()).isTrue();
        assertThat(webhook.outcome(event("checkout.session.async_payment_failed", "unpaid", id)).orElseThrow().succeeded()).isFalse();
        assertThat(webhook.outcome(event("checkout.session.expired", "unpaid", id)).orElseThrow().succeeded()).isFalse();
    }

    @Test
    void unknownEventsAndBadReferencesAreIgnored() {
        assertThat(webhook.outcome(event("charge.refunded", "paid", UUID.randomUUID().toString()))).isEmpty();
        assertThat(webhook.outcome(event("checkout.session.completed", "paid", "not-a-uuid"))).isEmpty();
    }
}
