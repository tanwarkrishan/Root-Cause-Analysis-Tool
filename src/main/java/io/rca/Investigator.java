package io.rca;

import io.rca.IncidentLens.Settings;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.regex.Pattern;

@Service
class Investigator {
    enum Signal {
        MEMORY("outofmemoryerror|java heap space", "Check heap use and GC before the failure"),
        POOL("connection pool exhausted|connection is not available, request timed out",
                "Compare active connections with pool limits and inspect slow queries"),
        DNS("unknownhostexception|name or service not known", "Check DNS resolution from the affected instance"),
        REFUSED("connection refused", "Verify the dependency address and listener"),
        PAYMENT("payment declined|payment failed", "Check the gateway decline code and payment status before retrying"),
        AUTH("unauthorized|invalid credentials|authentication failed", "Check credential expiry and recent rotations"),
        NULL_POINTER("nullpointerexception", "Inspect the first application stack frame and input"),
        TIMEOUT("timeout|timed out", "Compare downstream latency with the request deadline"),
        OTHER(".*", "Inspect unmatched events in Splunk");

        final Pattern pattern;
        final String check;
        Signal(String regex, String check) {
            pattern = Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
            this.check = check;
        }
        static Signal detect(String message) {
            for (Signal s : values()) if (s.pattern.matcher(message).find()) return s;
            return OTHER;
        }
    }

    record Group(String application, Signal signal) {}
    record Evidence(Group group, int count, String sampleTime) {}
    record Report(boolean demo, String mode, int eventCount, boolean limitReached,
                  Evidence suspect, String nextCheck, List<Evidence> evidence) {}
    private final Settings config;
    private final Splunk splunk;
    private final Remote remote;

    Investigator(Settings config, Splunk splunk, Remote remote) {
        this.config = config;
        this.splunk = splunk;
        this.remote = remote;
    }

    Report run(int minutes, String trace) throws Exception {
        return analyze(splunk.search(minutes, trace), !trace.isEmpty(), config.ai());
    }

    Report analyze(List<Splunk.Event> events, boolean traced, boolean useAi) {
        Map<Group,Evidence> groups = new LinkedHashMap<>();
        for (var event : events) {
            var key = new Group(event.app(), Signal.detect(event.message()));
            groups.merge(key, new Evidence(key, 1, event.time()),
                    (a,b) -> new Evidence(key, a.count()+1, a.sampleTime()));
        }
        var evidence = new ArrayList<>(groups.values());
        evidence.sort(Comparator.comparingInt((Evidence e) -> e.group.signal.ordinal())
                .thenComparing(Comparator.comparingInt(Evidence::count).reversed()));
        var candidates = evidence.stream().filter(e -> e.group.signal != Signal.OTHER).limit(30).toList();
        Evidence suspect = candidates.isEmpty() ? null : candidates.getFirst();
        String mode = "rules";
        if (useAi && suspect != null) {
            try {
                suspect = select(candidates, traced);
                mode = "ai";
            } catch (Exception failed) {
                mode = "rules-ai-unavailable";
            }
        }
        return new Report(config.demo(), mode, events.size(), events.size() >= 500, suspect,
                suspect == null ? "Insufficient evidence. Check the search window and log fields."
                                : suspect.group.signal.check, evidence);
    }

    private Evidence select(List<Evidence> candidates, boolean traced) throws Exception {
        Map<String,Integer> aliases = new HashMap<>();
        var signals = new ArrayList<Map<String,Object>>();
        for (var e : candidates) {
            int app = aliases.computeIfAbsent(e.group.application, k -> aliases.size());
            signals.add(Map.of("id", signals.size(), "app", app, "signal", e.group.signal, "count", e.count));
        }
        String instruction = "Rank possible initiating failures over secondary symptoms. "
                + "Repeated timeouts may be downstream effects. Events "
                + (traced ? "share a trace." : "may be unrelated.")
                + " Return JSON with one integer field id from the candidates, or -1 if inconclusive.";
        var payload = Map.of("model", config.model(), "response_format", Map.of("type","json_object"),
                "messages", List.of(Map.of("role","system","content",instruction),
                        Map.of("role","user","content",remote.json.writeValueAsString(signals))));
        String answer = remote.post(config.aiUrl(), config.key(), "application/json",
                remote.json.writeValueAsString(payload));
        var content = remote.json.readTree(answer).at("/choices/0/message/content").asText();
        var id = remote.json.readTree(content).required("id");
        if (!id.isInt()) throw new IllegalArgumentException();
        return id.intValue() == -1 ? null : candidates.get(id.intValue());
    }
}
