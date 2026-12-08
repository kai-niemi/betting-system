package se.cloudneutral.betting.customer;

import java.util.Arrays;
import java.util.LinkedList;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.resilience.annotation.EnableResilientMethods;

import se.cloudneutral.betting.core.aspect.AdvisorOrder;

@Configuration
@ConfigurationPropertiesScan(basePackageClasses = CustomerApplication.class)
@SpringBootApplication(exclude = {
        DataSourceAutoConfiguration.class,
})
@EnableAspectJAutoProxy(proxyTargetClass = true)
@EnableJpaRepositories(basePackageClasses = CustomerApplication.class, enableDefaultTransactions = false)
@EnableResilientMethods(proxyTargetClass = true, order = AdvisorOrder.TRANSACTION_BEFORE_ADVISOR)
public class CustomerApplication {
    public static void main(String[] args) {
        LinkedList<String> argsList = new LinkedList<>(Arrays.asList(args));
        LinkedList<String> passThroughArgs = new LinkedList<>();

        while (!argsList.isEmpty()) {
            String arg = argsList.pop();
            passThroughArgs.add(arg);
        }

        new SpringApplicationBuilder(CustomerApplication.class)
                .logStartupInfo(true)
                .web(WebApplicationType.SERVLET)
                .run(passThroughArgs.toArray(new String[] {}));
    }
}
