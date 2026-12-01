package pl.rynek.payment.provider;

/**
 * Wybór dostawcy płatności. Jawne {@code PAYMENT_PROVIDER} ({@code sandbox} albo {@code stripe}) wygrywa; bez niego Stripe
 * włącza się sam, gdy jest {@code STRIPE_SECRET_KEY}, a bez klucza działa symulator. Warunki wykluczają się, więc w kontekście
 * jest zawsze dokładnie jeden {@link PaymentProvider}, a strona symulatora („Zapłać”) nie istnieje przy prawdziwych płatnościach.
 */
public final class ProviderSelection {

    private static final String PROVIDER = "'${rynek.payments.provider:}'";
    private static final String KEY = "'${rynek.payments.stripe.secret-key:}'";

    public static final String SANDBOX_ON = PROVIDER + "=='sandbox' or (" + PROVIDER + "=='' and " + KEY + "=='')";
    public static final String STRIPE_ON = PROVIDER + "=='stripe' or (" + PROVIDER + "=='' and " + KEY + "!='')";

    private ProviderSelection() {
    }
}
