package com.eval.gameeval.integration.ai;

import com.eval.gameeval.integration.BaseIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;

class AiRunBudgetIntegrationTest extends BaseIntegrationTest {
    @Autowired JdbcTemplate db;

    @Test
    void schemaHasUniqueOperationAndNoRawContent() {
        assertThat(db.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='ai_generation_run'", String.class))
                .contains("requester_id", "feature", "idempotency_key", "input_hash", "status", "lease_until")
                .doesNotContain("prompt", "response", "draft");
        assertThat(db.queryForList("SELECT group_concat(column_name ORDER BY seq_in_index) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='ai_generation_run' AND non_unique=0 GROUP BY index_name", String.class))
                .contains("requester_id,feature,idempotency_key");
    }
}
