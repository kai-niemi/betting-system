package se.cloudneutral.betting.client;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.shell.jline.PromptProvider;

@SpringBootApplication
@ConfigurationPropertiesScan(basePackageClasses = ClientApplication.class)
public class ClientApplication implements PromptProvider {
    public static void main(String[] args) {
        new SpringApplicationBuilder(ClientApplication.class)
                .logStartupInfo(true)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.CONSOLE)
                .run(args);
    }

    @Override
    public AttributedString getPrompt() {
        return new AttributedStringBuilder()
                .append("betting-system", AttributedStyle.DEFAULT
                        .foreground(AttributedStyle.GREEN | AttributedStyle.BRIGHT))
                .append(" $ ", AttributedStyle.DEFAULT
                        .foreground(AttributedStyle.BLUE | AttributedStyle.BRIGHT))
                .toAttributedString();
    }
}

