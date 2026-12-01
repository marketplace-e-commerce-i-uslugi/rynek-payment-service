# rynek-payment-service

Mikroserwis platformy **Rynek**: `payment-service` — płatności i wypłaty

Zakres, endpointy i zdarzenia są opisane w `README.md`. Płatności za zamówienia, zaliczki za rezerwacje, zwroty, saldo sprzedawcy i automatyczne wypłaty działają z dostawcą `sandbox` albo ze Stripe (`provider.StripeProvider`, `StripeWebhook`; wybór w `provider.ProviderSelection`: Stripe włącza się z `STRIPE_SECRET_KEY`, a wtedy symulator i jego strona są wyłączone). PostgreSQL + Flyway, JWT z JWKS identity. Nie dodawaj logiki bez wyraźnej prośby.

## Wspólne konwencje API (§1 dokumentu architektury)

| Temat | Zasada |
|---|---|
| Prefiks | `/api/v1/...`, gateway kieruje po prefiksie ścieżki |
| Auth | JWT Bearer wystawiany przez `identity-service`, walidowany w gateway i w serwisach (Spring Security Resource Server) |
| Role | `BUYER`, `SERVICE_PROVIDER`, `MERCHANT`, `ADMIN`; jeden użytkownik może mieć kilka |
| Paginacja | kursorowa: `?cursor=...&limit=20` → `{items, nextCursor}` |
| Kwoty | liczba całkowita w groszach + waluta: `{"amount": 38900, "currency": "PLN"}` |
| Błędy | RFC 7807 (`application/problem+json`) |
| Idempotencja | nagłówek `Idempotency-Key` na `POST /orders`, `POST /payments`, `POST /bookings` |
| Język | `Accept-Language: pl-PL`, treści błędów po polsku |
| Ścieżki wewnętrzne | `/internal/...` — tylko między serwisami, nieudostępnione przez gateway |
| Zdarzenia | Kafka, nazwy `domena.zdarzenie` (sekcja 17) |

Legenda kolumny **Dostęp**: `pub` = bez logowania, `user` = zalogowany, `seller` = właściciel kanału (usługodawca lub merchant), `admin`, `int` = wewnętrzny.

## Stack

- Java 25, Spring Boot 4.1 (Maven, `./mvnw`)
- Dane: PostgreSQL (Flyway); testy na Testcontainers
- Zdarzenia: Kafka, nazwy `domena.zdarzenie`

## Powiązane repozytoria

- `rynek-docs`: pełny dokument architektury, design system, koncepcja produktu
- `rynek-contracts`: OpenAPI i schematy zdarzeń (źródło prawdy dla interfejsów między serwisami)
- `rynek-infra`: lokalne środowisko i wdrożenia

## Struktura kodu

- `pl.rynek.payment.api`: kontrolery REST (pełne ścieżki w adnotacjach), `api.dto`: rekordy żądań i odpowiedzi, `common.NotImplemented`: odpowiedź 501; `payments`: płatność, statusy, rozliczenie i potwierdzanie zamówień, przychód sprzedawcy (`SellerEarning`) i zwroty (`RefundService`); `payouts`: saldo, rachunek (IBAN) i wypłaty; `provider`: `PaymentProvider`, symulator `SandboxProvider`, podpis webhooków; `clients`: klienci order-service i booking-service; `config`: security, błędy RFC 7807 po polsku
- Konfiguracja: `src/main/resources/application.yml`
- Port lokalny: 8092
