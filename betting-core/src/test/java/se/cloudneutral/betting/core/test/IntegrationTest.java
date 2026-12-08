package se.cloudneutral.betting.core.test;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Marks a Spring Boot integration test that runs against the Docker Compose
 * infrastructure started by {@code scripts/docker-up.sh}.
 * <ul>
 *     <li>Tagged {@code integration}, so it only runs under {@code ./mvnw -Pit verify} (failsafe).</li>
 *     <li>Fails fast with a clear message if CockroachDB or Kafka is not reachable
 *     ({@link InfrastructureCheckExtension}).</li>
 *     <li>Activates the {@code it} profile: {@code *_it} databases and {@code it_}-prefixed topics,
 *     consumer groups and Kafka Streams application id. The demo's databases and topics are never touched.</li>
 *     <li>Cleans and re-migrates the {@code *_it} database when the context starts, after cancelling that
 *     database's changefeed jobs ({@link ItFlywayConfiguration}).</li>
 *     <li>Shares one context per module: classes with the same configuration reuse the cached context,
 *     so the database is cleaned once per context, not once per class. A class with its own beans
 *     (a nested {@code @TestConfiguration}, {@code @MockitoBean}) gets its own context; each module's
 *     {@code spring.properties} sets {@code spring.test.context.cache.maxSize=1}, so the previous
 *     context is closed before the new one starts and cleans the database.</li>
 * </ul>
 * <p>
 * <b>Tables are not empty.</b> Earlier classes in the same context leave their rows, and listeners
 * may book messages from the shared topics in the background. Assert on ids the test created, or on
 * invariants that hold for every row (as {@code LedgerInvariantsTest} does), never on table counts.
 * <p>
 * <b>Topics are not cleaned.</b> The {@code it_} topics live in the shared Kafka broker and keep their
 * messages across test classes and across runs. Any test that reads a topic directly must filter on
 * ids (event, bet, customer) that the test itself created, and must not assume the topic is empty.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Tag("integration")
@ExtendWith(InfrastructureCheckExtension.class)
@SpringBootTest
@ActiveProfiles("it")
@Import(ItFlywayConfiguration.class)
public @interface IntegrationTest {
}
