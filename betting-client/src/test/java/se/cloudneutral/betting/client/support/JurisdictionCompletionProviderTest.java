package se.cloudneutral.betting.client.support;

import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.shell.core.command.CommandOption;
import org.springframework.shell.core.command.completion.CompletionContext;
import org.springframework.shell.core.command.completion.CompletionProposal;

import se.cloudneutral.betting.api.model.Jurisdiction;
import static org.assertj.core.api.Assertions.assertThat;

@Tag("unit")
class JurisdictionCompletionProviderTest {
    private static final CommandOption JURISDICTION = CommandOption.with()
            .longName("jurisdiction").shortName('j').type(Jurisdiction.class).build();

    private final JurisdictionCompletionProvider provider = new JurisdictionCompletionProvider();

    @Test
    void proposesEveryJurisdictionWithCountryAndRegion() {
        List<CompletionProposal> proposals = provider.apply(context(List.of("--jurisdiction", ""), JURISDICTION));

        assertThat(proposals).extracting(CompletionProposal::value)
                .hasSize(Jurisdiction.values().length).contains("SE", "BE");
        assertThat(proposals).filteredOn(p -> p.value().equals("SE")).singleElement()
                .satisfies(p -> {
                    assertThat(p.description()).isEqualTo("Sweden");
                    assertThat(p.category()).isEqualTo("eu-north");
                });
    }

    @Test
    void inlineValueKeepsTheOptionInTheProposal() {
        assertThat(provider.apply(context(List.of("--jurisdiction=S"), JURISDICTION)))
                .extracting(CompletionProposal::value).contains("--jurisdiction=SE");
        assertThat(provider.apply(context(List.of("-j=S"), JURISDICTION)))
                .extracting(CompletionProposal::value).contains("-j=SE");
    }

    @Test
    void otherOptionsGetTheDefaultCompletion() {
        CommandOption resend = CommandOption.with().longName("resend").type(boolean.class).build();

        assertThat(provider.apply(context(List.of("--resend", ""), resend))).isEmpty();
        assertThat(provider.apply(context(List.of(""), null))).isEmpty();
    }

    private static CompletionContext context(List<String> words, CommandOption option) {
        int last = words.size() - 1;
        return new CompletionContext(words, last, words.get(last).length(), null, option);
    }
}
