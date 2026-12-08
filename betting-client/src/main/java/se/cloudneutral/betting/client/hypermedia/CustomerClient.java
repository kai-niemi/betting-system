package se.cloudneutral.betting.client.hypermedia;

import java.net.URI;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import tools.jackson.databind.json.JsonMapper;

@Component
public class CustomerClient extends HypermediaClient {
    public CustomerClient(RestClient.Builder builder,
                          JsonMapper jsonMapper,
                          @Value("${app.api.customer-root-uri}") URI rootUri) {
        super(builder, jsonMapper, rootUri);
    }
}
