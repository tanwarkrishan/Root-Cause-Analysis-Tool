package io.rca;

import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.nio.charset.StandardCharsets;

@Component
class Remote {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    final ObjectMapper json;

    Remote(ObjectMapper json) { this.json = json; }

    String post(String endpoint, String token, String type, String body) throws Exception {
        URI uri = URI.create(endpoint);
        if (!"https".equals(uri.getScheme()) || token.isBlank())
            throw new IllegalArgumentException();
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(35))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", type)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IllegalStateException();
        return response.body();
    }
}
