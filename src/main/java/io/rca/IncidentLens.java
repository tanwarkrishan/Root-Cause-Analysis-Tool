package io.rca;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import java.util.*;

@SpringBootApplication
@EnableConfigurationProperties(IncidentLens.Settings.class)
@RestController
public class IncidentLens {
    @ConfigurationProperties("rca")
    record Settings(boolean demo, String splunkUrl, String token, String index,
                    boolean ai, String aiUrl, String key, String model) {}

    public static void main(String[] args) {
        SpringApplication.run(IncidentLens.class, args);
    }

    private final Investigator investigator;

    IncidentLens(Investigator investigator) {
        this.investigator = investigator;
    }

    @GetMapping("/api/analysis")
    ResponseEntity<?> analyze(@RequestParam(defaultValue="30") int minutes,
                              @RequestParam(defaultValue="") String trace) {
        if (minutes < 1 || minutes > 1440 || !trace.matches("[a-zA-Z0-9_-]{0,100}"))
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid minutes or trace"));
        try {
            return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                    .body(investigator.run(minutes, trace));
        } catch (Exception e) {
            return ResponseEntity.status(502).body(Map.of("error",
                    "Search failed. Check Splunk configuration, access and response format."));
        }
    }
}
