-- Identyfikator płatności u dostawcy (Stripe PaymentIntent, do zwrotów) i adres jego strony płatności.
ALTER TABLE payments ADD COLUMN provider_ref VARCHAR(255);
ALTER TABLE payments ADD COLUMN redirect_url TEXT;
