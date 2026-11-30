package com.questlearn.controller;

import com.questlearn.service.AdminService;
import com.questlearn.service.TelemetryService;
import com.questlearn.service.VerityAiClient;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The admin-only guard is declared on the controller and enforced by Spring
 * Security; this slice covers the contract a preflight parses.
 */
class AdminControllerTest {

    private final VerityAiClient verity = mock(VerityAiClient.class);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new AdminController(mock(AdminService.class), mock(TelemetryService.class), verity))
            .build();

    @Test
    void verificationReportsSuccessInTheBody() throws Exception {
        when(verity.verify()).thenReturn(new VerityAiClient.Verification(
                true, "ok", "Signed in and read a CSRF token.", "https://verity.test/api/v1"));

        mvc.perform(post("/api/v1/admin/verity/verify"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.reason").value("ok"))
                .andExpect(jsonPath("$.baseUrl").value("https://verity.test/api/v1"));
    }

    @Test
    void rejectedCredentialsComeBackAsAVerdictNotAnHttpError() throws Exception {
        when(verity.verify()).thenReturn(new VerityAiClient.Verification(
                false, "credentials",
                "The course materials service rejected this server's credentials.",
                "https://verity.test/api/v1"));

        mvc.perform(post("/api/v1/admin/verity/verify"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.reason").value("credentials"));
    }
}
