package se.cloudneutral.betting.api.model;

import java.math.BigDecimal;
import java.util.Currency;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("unit")
class MoneyTest {
    private static final Currency SEK = Currency.getInstance("SEK");

    private static final Currency JPY = Currency.getInstance("JPY");

    private static Money usd(String amount) {
        return Money.of(amount, Money.USD);
    }

    @Nested
    class Construction {
        @ParameterizedTest
        @CsvSource({
                "10.00, USD, 10.00",
                "0.01,  USD, 0.01",
                "10.00, SEK, 10.00",
                "100,   JPY, 100",
        })
        void acceptsAmountWithCurrencyDefaultScale(String amount, String currency, String expected) {
            Money money = Money.of(amount, currency);
            assertThat(money.getAmount()).isEqualByComparingTo(expected);
            assertThat(money.getAmount().scale())
                    .isEqualTo(Currency.getInstance(currency).getDefaultFractionDigits());
        }

        @ParameterizedTest
        @CsvSource({"10.5, USD", "10.001, USD", "10, USD", "10.5, SEK"})
        void rejectsWrongScaleForCurrencyWithFractionDigits(String amount, String currency) {
            assertThatThrownBy(() -> Money.of(amount, currency))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Wrong number of fraction digits");
        }

        @ParameterizedTest
        @CsvSource({"100.7, 101", "100.5, 100", "101.5, 102", "100.4, 100", "-100.7, -101", "100.00, 100"})
        void roundsHalfEvenForZeroDigitCurrency(String amount, String expected) {
            // Zero-digit currencies are rounded HALF_EVEN like the arithmetic (used to truncate: 100.7 -> 100)
            Money money = Money.of(amount, JPY);
            assertThat(money.getAmount()).isEqualByComparingTo(expected);
            assertThat(money.getAmount().scale()).isZero();
        }

        @Test
        void rejectsNulls() {
            assertThatThrownBy(() -> new Money(null, Money.USD)).isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new Money(BigDecimal.ONE, null)).isInstanceOf(NullPointerException.class);
        }

        @Test
        void parseAndZero() {
            assertThat(Money.parse("12.34 USD")).isEqualTo(usd("12.34"));
            assertThatThrownBy(() -> Money.parse("12.34")).isInstanceOf(IllegalArgumentException.class);
            assertThat(Money.zero(Money.USD)).isEqualTo(usd("0.00"));
            assertThat(Money.zero("JPY").getAmount()).isEqualByComparingTo("0");
        }
    }

    @Nested
    class Arithmetic {
        @Test
        void plusAndMinus() {
            assertThat(usd("10.00").plus(usd("0.05"), usd("1.10"))).isEqualTo(usd("11.15"));
            assertThat(usd("10.00").minus(usd("0.05"), usd("1.10"))).isEqualTo(usd("8.85"));
            assertThat(usd("1.00").minus(usd("2.50"))).isEqualTo(usd("-1.50"));
        }

        @Test
        void negate() {
            assertThat(usd("12.34").negate()).isEqualTo(usd("-12.34"));
            assertThat(usd("-12.34").negate()).isEqualTo(usd("12.34"));
        }

        @Test
        void isImmutable() {
            Money ten = usd("10.00");
            ten.plus(usd("1.00"));
            ten.multiply(3);
            assertThat(ten).isEqualTo(usd("10.00"));
        }

        @ParameterizedTest
        @CsvSource({"12.34, 3, 37.02", "12.34, 0, 0.00", "12.34, -2, -24.68"})
        void multiplyInt(String amount, int multiplier, String expected) {
            assertThat(usd(amount).multiply(multiplier)).isEqualTo(usd(expected));
        }

        @ParameterizedTest
        @CsvSource({
                // HALF_EVEN: ties go to the even neighbour
                "0.05, 0.5, 0.02",   // 0.025 -> 0.02
                "0.15, 0.5, 0.08",   // 0.075 -> 0.08
                "0.15, 2.1, 0.32",   // 0.315 -> 0.32
                "0.25, 2.1, 0.52",   // 0.525 -> 0.52
                "10.00, 1.5, 15.00",
                "10.00, 2.1, 21.00",
        })
        void multiplyDoubleRoundsHalfEven(String amount, double multiplier, String expected) {
            assertThat(usd(amount).multiply(multiplier)).isEqualTo(usd(expected));
        }

        @Test
        void multiplyDoubleUsesShortestDecimalRepresentation() {
            // multiply(double) goes through Double.toString, so a decimal literal such
            // as 2.1 is used exactly. Odds are FLOAT8 in CockroachDB and double in Java, so literal odds
            // survive the round trip. A value that was ever a float does not: (float) 2.1 widens to
            // 2.0999999046325684 and 0.15 * that rounds to 0.31, a cent short of 0.32.
            assertThat(usd("0.15").multiply(2.1)).isEqualTo(usd("0.32"));
            assertThat(usd("0.15").multiply((double) 2.1f)).isEqualTo(usd("0.31"));
            // Computed doubles carry binary error too: 0.1 + 0.2 = 0.30000000000000004
            assertThat(usd("0.05").multiply(0.1 + 0.2).getAmount()).isEqualByComparingTo("0.02");
        }

        @Test
        void multiplyJpyRoundsToWholeUnits() {
            assertThat(Money.of("101", JPY).multiply(1.5).getAmount()).isEqualByComparingTo("152"); // 151.5 -> 152
            assertThat(Money.of("103", JPY).multiply(0.5).getAmount()).isEqualByComparingTo("52");  // 51.5 -> 52
            assertThat(Money.of("105", JPY).multiply(0.5).getAmount()).isEqualByComparingTo("52");  // 52.5 -> 52
        }
    }

    @Nested
    class Sign {
        @Test
        void isPositiveIsTrueForZero() {
            // isPositive() means >= 0:
            // today isPositive() means ">= 0", so zero counts as positive.
            assertThat(usd("0.00").isPositive()).isTrue();
            assertThat(usd("0.01").isPositive()).isTrue();
            assertThat(usd("-0.01").isPositive()).isFalse();
        }

        @Test
        void isNegativeIsStrict() {
            assertThat(usd("0.00").isNegative()).isFalse();
            assertThat(usd("-0.01").isNegative()).isTrue();
        }

        @Test
        void comparisons() {
            assertThat(usd("2.00").isGreaterThan(usd("1.99"))).isTrue();
            assertThat(usd("2.00").isGreaterThanOrEqualTo(usd("2.00"))).isTrue();
            assertThat(usd("1.99").isLessThan(usd("2.00"))).isTrue();
            assertThat(usd("2.00").isLessThanOrEqualTo(usd("2.00"))).isTrue();
        }
    }

    @Nested
    class CurrencyMismatch {
        @Test
        void arithmeticAcrossCurrenciesIsRejected() {
            Money sek = Money.of("1.00", SEK);
            assertThatThrownBy(() -> usd("1.00").plus(sek)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> usd("1.00").minus(sek)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> usd("1.00").isGreaterThan(sek)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> usd("1.00").isLessThan(sek)).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void compareToRejectsMismatchedCurrencies() {
            // Used to compare bare amounts, so mixed-currency Money sorted by number alone
            assertThatThrownBy(() -> usd("1.00").compareTo(Money.of("1.00", SEK)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> java.util.List.of(usd("2.00"), Money.of("1.00", SEK)).stream().sorted().toList())
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(usd("1.00")).isNotEqualTo(Money.of("1.00", SEK));
        }

        @Test
        void compareToIsConsistentWithEqualsForConstructedValues() {
            // The constructor fixes the scale to the currency's digits, so 10.0 SEK can't be built at all
            assertThatThrownBy(() -> Money.of("10.0", SEK)).isInstanceOf(IllegalArgumentException.class);

            Money a = Money.of("10.00", SEK);
            Money b = Money.of(new java.math.BigDecimal("10.00"), SEK);
            Money c = Money.of("5.00", SEK).plus(Money.of("5.00", SEK));
            Money d = Money.of("20.00", SEK).multiply(0.5);
            for (Money other : java.util.List.of(b, c, d)) {
                assertThat(a.compareTo(other)).isZero();
                assertThat(a).isEqualTo(other);
            }
            // Zero-digit currency: 10.4 JPY rounds to scale 0, same as 10 JPY
            assertThat(Money.of("10.4", JPY).compareTo(Money.of("10", JPY))).isZero();
            assertThat(Money.of("10.4", JPY)).isEqualTo(Money.of("10", JPY));
        }

        @Test
        void deserializationGoesThroughTheConstructor() {
            // Jackson 3 uses the public (amount, currency) constructor, so the scale check applies:
            // deserialized values are consistent, and an amount with the wrong scale is rejected.
            // Over HTTP that rejection is a 400.
            tools.jackson.databind.json.JsonMapper mapper = tools.jackson.databind.json.JsonMapper.builder().build();
            Money deserialized = mapper.readValue("{\"amount\":10.00,\"currency\":\"SEK\"}", Money.class);
            assertThat(deserialized.compareTo(Money.of("10.00", SEK))).isZero();
            assertThat(deserialized).isEqualTo(Money.of("10.00", SEK));

            assertThatThrownBy(() -> mapper.readValue("{\"amount\":10.0,\"currency\":\"SEK\"}", Money.class))
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Wrong number of fraction digits");
        }

        @Test
        void compareToSameCurrency() {
            assertThat(usd("1.00").compareTo(usd("2.00"))).isNegative();
            assertThat(usd("2.00").compareTo(usd("2.00"))).isZero();
            assertThat(usd("2.00").compareTo(usd("1.00"))).isPositive();
            assertThatThrownBy(() -> usd("1.00").compareTo(null)).isInstanceOf(NullPointerException.class);
        }

        @Test
        void equalityIncludesCurrency() {
            assertThat(usd("1.00")).isEqualTo(usd("1.00")).hasSameHashCodeAs(usd("1.00"));
        }
    }
}
