package pl.rynek.payment.provider;

import java.time.Instant;
import java.util.UUID;

/**
 * Dostawca płatności (§ README: Przelewy24 / PayU / Stripe, decyzja biznesowa). Dane kart nigdy nie przechodzą przez
 * Rynek: karta i przelew kończą się u dostawcy, a wynik przychodzi webhookiem.
 */
public interface PaymentProvider {

    /** Nazwa w ścieżce webhooka {@code /payments/webhooks/{provider}}. */
    String name();

    /** Adres strony dostawcy, na którą przeglądarka przechodzi przy karcie i przelewie (symulator wylicza go z id płatności). */
    String redirectUrl(UUID paymentId);

    /**
     * Dane płatności przekazywane dostawcy przy jej rozpoczęciu: kwota w groszach (PLN), metoda ({@code BLIK}, {@code CARD},
     * {@code TRANSFER}) i adres ekranu potwierdzenia w Rynku, na który dostawca odsyła kupującego (po udanej i przerwanej płatności).
     */
    record StartRequest(UUID paymentId, long amount, String method, String description, String returnUrl) {
    }

    /**
     * Rozpoczyna płatność u dostawcy i zwraca adres jego strony płatności, na którą idzie kupujący (zapisywany przy płatności).
     * Domyślnie (symulator) adres wynika z id płatności. Błąd dostawcy: wyjątek.
     */
    default String start(StartRequest request) {
        return redirectUrl(request.paymentId());
    }

    /**
     * {@code true}: kod BLIK kupujący wpisuje w Rynku ({@link #authorizeBlik}). {@code false}: BLIK idzie przez stronę
     * dostawcy jak karta i przelew, a wynik przychodzi webhookiem.
     */
    default boolean blikInApp() {
        return true;
    }

    /** Autoryzacja kodu BLIK u dostawcy: {@code true} = bank zaakceptował. */
    boolean authorizeBlik(UUID paymentId, long amount, String code);

    /** Zwrot części albo całości zaksięgowanej płatności na rachunek kupującego. Błąd dostawcy: wyjątek. */
    void refund(UUID paymentId, long amount);

    /** Zlecenie przelewu wypłaty na rachunek sprzedawcy. Błąd dostawcy: wyjątek. */
    void transfer(UUID payoutId, String iban, long amount);

    /** Czy zlecony przelew wypłaty dotarł na rachunek (status „Wypłacono”). */
    boolean transferArrived(UUID payoutId, Instant orderedAt, Instant now);
}
