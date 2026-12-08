package se.cloudneutral.betting.core.test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Fails an integration test class before its Spring context starts if the compose
 * infrastructure (CockroachDB on 26257, Kafka on 9092) does not accept connections.
 * The probe runs once per JVM and the result is cached in the root store.
 */
public class InfrastructureCheckExtension implements BeforeAllCallback {
    private static final int TIMEOUT_MILLIS = 2_000;

    private static final ExtensionContext.Namespace NAMESPACE
            = ExtensionContext.Namespace.create(InfrastructureCheckExtension.class);

    @Override
    public void beforeAll(ExtensionContext context) {
        String failure = context.getRoot().getStore(NAMESPACE)
                .getOrComputeIfAbsent("result", key -> probe(), String.class);
        if (!failure.isEmpty()) {
            throw new IllegalStateException(failure);
        }
    }

    private static String probe() {
        List<String> down = new ArrayList<>();
        check("CockroachDB", "localhost", 26257, down);
        check("Kafka", "localhost", 9092, down);
        if (down.isEmpty()) {
            return "";
        }
        return "Integration test infrastructure is not reachable: " + String.join(", ", down)
               + ". Run scripts/docker-up.sh first.";
    }

    private static void check(String name, String host, int port, List<String> down) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), TIMEOUT_MILLIS);
        } catch (IOException e) {
            down.add(name + " (" + host + ":" + port + ")");
        }
    }
}
