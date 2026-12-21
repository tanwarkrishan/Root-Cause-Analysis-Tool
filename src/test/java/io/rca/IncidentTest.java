package io.rca;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.rca.IncidentLens.Settings;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"rca.demo=true","rca.ai=false"})
@AutoConfigureMockMvc
class IncidentTest {
    @Autowired MockMvc api;

    @Test void demo() throws Exception {
        api.perform(get("/api/analysis")).andExpect(status().isOk())
                .andExpect(jsonPath("$.suspect.group.application").value("orders"))
                .andExpect(jsonPath("$.suspect.count").value(2));
        api.perform(get("/api/analysis?trace=absent")).andExpect(jsonPath("$.eventCount").value(0));
    }

    @Test void invalidInput() throws Exception {
        api.perform(get("/api/analysis?minutes=1441")).andExpect(status().isBadRequest());
        api.perform(get("/api/analysis").param("trace","* | delete")).andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @CsvSource({"UnknownHostException,DNS","Connection refused,REFUSED","OutOfMemoryError,MEMORY",
            "unauthorized,AUTH","NullPointerException,NULL_POINTER","unrecognized,OTHER"})
    void classify(String text, String expected) {
        assertEquals(expected, Investigator.Signal.detect(text).name());
    }

    static class Stub extends Remote {
        String rows = row("private-app","ERROR timeout password=secret") + row("other","ERROR connection refused");
        String choice = "1";
        Stub() { super(new ObjectMapper()); }
        String row(String app, String msg) {
            return "{\"result\":{\"_time\":\"now\",\"application\":\""+app+"\",\"detail\":\""+msg+"\"}}\n";
        }
        @Override String post(String url, String token, String type, String body) {
            if (url.contains("export")) {
                assertTrue(body.contains("earliest_time=-15m"));
                assertTrue(body.contains("trace_id%3D%22abc%22"));
                return rows;
            }
            assertFalse(body.contains("secret") || body.contains("private-app") || body.contains("abc"));
            return "{\"choices\":[{\"message\":{\"content\":\"{\\\"id\\\":"+choice+"}\"}}]}";
        }
    }
    Stub stub = new Stub();
    Settings settings = new Settings(false,"https://splunk","token","prod",true,"https://model","key","model");
    Investigator agent = new Investigator(settings,new Splunk(settings,stub),stub);

    @Test void modelCanRerankOrAbstain() throws Exception {
        var result = agent.run(15,"abc");
        assertEquals("ai",result.mode());
        assertEquals("private-app",result.suspect().group().application());
        stub.choice = "-1";
        assertNull(agent.run(15,"abc").suspect());
    }

    @Test void invalidChoiceUsesRules() throws Exception {
        stub.choice = "90";
        var result = agent.run(15,"abc");
        assertEquals("rules-ai-unavailable",result.mode());
        assertEquals("other",result.suspect().group().application());
    }

    @Test void searchErrorIsSanitized() {
        stub.rows = "{\"messages\":[{\"text\":\"secret\"}]}";
        var response = new IncidentLens(agent).analyze(15,"abc");
        assertEquals(502,response.getStatusCode().value());
        assertFalse(response.toString().contains("secret"));
    }
}
