package io.rca;

import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Component;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import io.rca.IncidentLens.Settings;

@Component
class Splunk {
    record Event(String time, String app, String message) {}
    private final Settings config;
    private final Remote remote;

    Splunk(Settings config, Remote remote) {
        this.config = config;
        this.remote = remote;
    }

    List<Event> search(int minutes, String trace) throws Exception {
        if (config.demo()) {
            if (!trace.isEmpty() && !trace.equals("demo-1")) return List.of();
            return List.of(new Event("-45s","checkout","upstream timeout"),
                    new Event("-48s","orders","SQL connection pool exhausted"),
                    new Event("-51s","orders","SQL connection pool exhausted"));
        }
        if (!config.index().matches("[a-zA-Z0-9_-]+")) throw new IllegalArgumentException();
        String spl = "search index=\"" + config.index() + "\" (ERROR OR FATAL OR Exception OR timeout)"
                + (trace.isEmpty() ? "" : " trace_id=\"" + trace + "\"")
                + " | head 500 | eval application=coalesce(service_name,service,application,app),"
                + " detail=substr(_raw,1,2000) | table _time application detail";
        String body = "output_mode=json&preview=false&earliest_time=-" + minutes
                + "m&latest_time=now&search=" + URLEncoder.encode(spl, StandardCharsets.UTF_8);
        String data = remote.post(config.splunkUrl() + "/services/search/v2/jobs/export",
                config.token(), "application/x-www-form-urlencoded", body);
        List<Event> events = new ArrayList<>();
        try (MappingIterator<JsonNode> rows = remote.json.readerFor(JsonNode.class).readValues(data)) {
            while (rows.hasNextValue()) {
                JsonNode row = rows.nextValue();
                if (row.path("preview").asBoolean()) continue;
                if (row.has("error") || row.has("messages") && !row.path("messages").isEmpty())
                    throw new IllegalStateException();
                JsonNode result = row.required("result");
                events.add(new Event(result.required("_time").asText(),
                        result.path("application").asText("unknown"), result.required("detail").asText()));
            }
        }
        return events;
    }
}
