package se.cloudneutral.betting.core.idempotency;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IdempotencyProperties.class)
@Import({
        IdempotencyService.class,
        IdempotencyRepository.class
})
public class IdempotencyConfiguration {
}
