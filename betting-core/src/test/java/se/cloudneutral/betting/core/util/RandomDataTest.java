package se.cloudneutral.betting.core.util;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.util.Pair;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("unit")
class RandomDataTest {
    @Test
    void namesWithSpacesAndApostrophesGiveValidEmails() {
        // Surnames include "De La Cruz" and "O'Brien"; enough draws to hit them (6 of 999 surnames)
        for (int i = 0; i < 20_000; i++) {
            Pair<String, String> nameAndEmail = RandomData.randomFullNameAndEmail("betting.com");
            assertThat(nameAndEmail.getSecond())
                    .as("email for %s", nameAndEmail.getFirst())
                    .matches("[a-z]+\\.[a-z]+@betting\\.com");
        }
    }

    @Test
    void quotesAreAttributedAndFitAnAccountDescription() {
        assertThat(RandomData.QUOTES).allSatisfy(quote ->
                assertThat(quote).matches(".+ - [A-Z][\\w .]+").hasSizeLessThanOrEqualTo(1024));
        assertThat(RandomData.QUOTES).contains(RandomData.randomQuote());
    }
}
