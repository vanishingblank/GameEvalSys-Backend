package com.eval.gameeval.integration.ai;

import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AiCapabilityWebIntegrationTest extends BaseAuthWebIntegrationTest {
    @Test
    void disabledDraftsCannotBeCalledEvenWithAdminCredentials() throws Exception {
        mockMvc.perform(post("/ai/scoring-standards/drafts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearer(login(ADMIN).token()))
                        .header("Idempotency-Key", "disabled-request")
                        .content("{\"brief\":\"请为课程合成的电子游戏作业拟定一份打分标准和指标说明\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.data.errorCode").value("AI_UNAVAILABLE"));
    }

    @Test
    void authenticatedDiscoveryDefaultsToDisabled() throws Exception {
        mockMvc.perform(get("/ai/capabilities")).andExpect(status().isUnauthorized());
        for (String account : new String[]{ADMIN, NORMAL}) {
            mockMvc.perform(get("/ai/capabilities").header("Authorization", bearer(login(account).token())))
                    .andExpect(status().isOk()).andExpect(header().exists("X-Request-Id"))
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.rubricDraft").value(false))
                    .andExpect(jsonPath("$.data.statisticsReport").value(false))
                    .andExpect(jsonPath("$.data.submissionReview").value(false));
        }
    }
}
