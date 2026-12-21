package io.rca;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("lab")
@AutoConfigureMockMvc
class ServiceLabTest {
    @Autowired MockMvc api;

    @ParameterizedTest
    @CsvSource({
        "POOL,ORDER,POOL,503,2",
        "PAYMENT,PAYMENT,PAYMENT,502,4",
        "INVENTORY_DOWN,INVENTORY,REFUSED,502,3",
        "ORDER_DOWN,ORDER,REFUSED,503,2",
        "LOGIN_FAIL,LOGIN,AUTH,401,1",
        "LOGIN_TIMEOUT,LOGIN,TIMEOUT,504,1"
    })
    void identifyAndRecover(String fault, String app, String signal, int code, int steps) throws Exception {
        api.perform(post("/api/lab/" + fault).contentType("application/json").content("{}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.analysis.suspect.group.application").value(app))
            .andExpect(jsonPath("$.analysis.suspect.group.signal").value(signal))
            .andExpect(jsonPath("$.checkoutStatus").value(code))
            .andExpect(jsonPath("$.steps.length()").value(steps))
            .andExpect(jsonPath("$.recovered").value(true));
    }
}
