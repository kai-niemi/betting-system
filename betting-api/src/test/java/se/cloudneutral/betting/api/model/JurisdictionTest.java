package se.cloudneutral.betting.api.model;

import java.util.Arrays;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("unit")
class JurisdictionTest {
    @Test
    void eachJurisdictionIsADifferentCountry() {
        assertThat(Arrays.stream(Jurisdiction.values()).map(Jurisdiction::getCountry)).doesNotHaveDuplicates();
    }

    @ParameterizedTest
    @CsvSource({"DE, Germany", "DK, Denmark", "HR, Croatia", "HU, Hungary", "IT, Italy", "SE, Sweden"})
    void countryIsTheEnglishName(Jurisdiction jurisdiction, String country) {
        assertThat(jurisdiction.getCountry()).isEqualTo(country);
    }
}
