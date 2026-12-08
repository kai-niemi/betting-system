package se.cloudneutral.betting.client.support;

import java.util.Arrays;
import java.util.List;

import org.springframework.shell.core.command.CommandOption;
import org.springframework.shell.core.command.completion.CompletionContext;
import org.springframework.shell.core.command.completion.CompletionProposal;
import org.springframework.shell.core.command.completion.CompletionProvider;
import org.springframework.shell.core.command.completion.DefaultCompletionProvider;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.api.model.Jurisdiction;

/**
 * Completes {@link Jurisdiction} option values with the country as description, grouped by region. Any other
 * option falls back to Spring Shell's default (enum constants).
 */
@Component(JurisdictionCompletionProvider.BEAN_NAME)
public class JurisdictionCompletionProvider implements CompletionProvider {
    public static final String BEAN_NAME = "jurisdictionCompletionProvider";

    private final CompletionProvider fallback = new DefaultCompletionProvider();

    @Override
    public List<CompletionProposal> apply(CompletionContext context) {
        CommandOption option = context.getCommandOption();
        if (option == null || option.type() != Jurisdiction.class) {
            return fallback.apply(context);
        }
        String prefix = inlinePrefix(context.currentWord(), option);
        return Arrays.stream(Jurisdiction.values())
                .map(jurisdiction -> new CompletionProposal(prefix + jurisdiction.name())
                        .displayText(jurisdiction.name())
                        .description(jurisdiction.getCountry())
                        .category(jurisdiction.getRegion()))
                .toList();
    }

    /**
     * For "--jurisdiction=SE" the proposal has to carry the option, as it's all one word.
     */
    private static String inlinePrefix(String currentWord, CommandOption option) {
        if (currentWord == null) {
            return "";
        }
        if (option.longName() != null && currentWord.startsWith("--" + option.longName() + "=")) {
            return "--" + option.longName() + "=";
        }
        if (option.shortName() != ' ' && currentWord.startsWith("-" + option.shortName() + "=")) {
            return "-" + option.shortName() + "=";
        }
        return "";
    }
}
