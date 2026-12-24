package com.eval.gameeval.mapper;

import org.apache.ibatis.annotations.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Mapper
public interface AiGenerationMapper {
    // Applies only to this statement. Never leave a deadline on a pooled MariaDB connection.
    String TIMED = "SET STATEMENT max_statement_time=CAST(#{seconds} AS DECIMAL(8,6)) FOR ";

    @Insert(TIMED + """
        INSERT INTO ai_generation_run
          (requester_id,feature,idempotency_key,input_hash,provider,model,prompt_version,schema_version,
           status,started_at,lease_until)
        VALUES (#{user},#{feature},#{key},#{hash},#{provider},#{model},#{promptVersion},#{schemaVersion},
                'RUNNING',#{now},DATE_ADD(#{now},INTERVAL 2 MINUTE))
        """)
    int insertRun(long user, String feature, String key, String hash, String provider, String model,
                  String promptVersion, String schemaVersion, LocalDateTime now, double seconds);

    @Select(TIMED + """
        SELECT EXISTS (
          SELECT 1 FROM ai_generation_run
          WHERE feature='REVIEW' AND input_hash=#{hash} AND status='RUNNING'
        ) AND NOT EXISTS (
          SELECT 1 FROM ai_generation_run
          WHERE requester_id=#{user} AND feature='REVIEW' AND idempotency_key=#{key}
        )
        """)
    boolean hasConcurrentReview(long user, String key, String hash, double seconds);

    @Select("SELECT LAST_INSERT_ID()")
    long insertedId();

    @Select("""
        SELECT input_hash FROM ai_generation_run WHERE requester_id=#{user} AND feature=#{feature}
          AND idempotency_key=#{key}
        """)
    String fingerprint(long user, String feature, String key);

    @Insert(TIMED + """
        INSERT INTO ai_budget_bucket (period_type,period_start,requester_id,feature)
        VALUES (#{period},#{start},#{user},#{feature}) ON DUPLICATE KEY UPDATE amount=amount
        """)
    void ensureBucket(String period, LocalDateTime start, long user, String feature, double seconds);

    @Update(TIMED + """
        UPDATE ai_budget_bucket SET amount=amount+#{amount}
        WHERE period_type=#{period} AND period_start=#{start} AND requester_id=#{user}
          AND feature=#{feature} AND amount<=#{limit}-#{amount}
        """)
    int reserve(String period, LocalDateTime start, long user, String feature, long amount, long limit, double seconds);

    @Insert(TIMED + """
        INSERT INTO ai_generation_call (run_id,attempt,budget_day,reserved_tokens,status,started_at)
        VALUES (#{id},#{attempt},#{day},#{tokens},'RESERVED',#{now})
        """)
    void insertCall(long id, int attempt, LocalDate day, long tokens, LocalDateTime now, double seconds);

    @Update(TIMED + """
        UPDATE ai_generation_run SET attempts=#{attempt}
        WHERE id=#{id} AND requester_id=#{user} AND feature=#{feature} AND status='RUNNING'
          AND attempts=#{attempt}-1
        """)
    int nextAttempt(long id, int attempt, long user, String feature, double seconds);

    @Update(TIMED + """
        UPDATE ai_generation_call SET status=#{state}, input_tokens=#{input}, output_tokens=#{output}, ended_at=#{now}
        WHERE run_id=#{id} AND batch_no=0 AND attempt=#{attempt} AND status='RESERVED'
        """)
    int settle(long id, int attempt, String state, Long input, Long output, LocalDateTime now, double seconds);

    @Update(TIMED + """
        UPDATE ai_budget_bucket SET amount=amount+#{delta}
        WHERE period_type=#{period} AND period_start=#{start} AND requester_id=#{user} AND feature=#{feature}
        """)
    int adjust(String period, LocalDateTime start, long user, String feature, long delta, double seconds);

    @Update(TIMED + """
        UPDATE ai_generation_run SET input_tokens=input_tokens+#{input}, output_tokens=output_tokens+#{output}
        WHERE id=#{id}
        """)
    void addUsage(long id, long input, long output, double seconds);

    @Select(TIMED + "SELECT id FROM ai_generation_run WHERE id=#{id} AND status='RUNNING' FOR UPDATE")
    Long lockRunning(long id, double seconds);

    @Update(TIMED + """
        UPDATE ai_generation_run SET status=#{state},error_code=#{error},ended_at=#{now},lease_until=NULL
        WHERE id=#{id} AND status='RUNNING' AND (#{state}='FAILED' OR lease_until>#{now})
        """)
    int finish(long id, String state, String error, LocalDateTime now, double seconds);

    @Update(TIMED + """
        UPDATE ai_generation_call SET status='UNKNOWN', ended_at=#{now}
        WHERE run_id=#{id} AND status='RESERVED'
        """)
    void markUnresolved(long id, LocalDateTime now, double seconds);

    @Update("""
        UPDATE ai_generation_run r LEFT JOIN ai_generation_call c
        ON c.run_id=r.id AND c.status='RESERVED'
        SET r.status='FAILED',r.error_code='AI_EXPIRED',r.ended_at=#{now},r.lease_until=NULL,
            c.status='UNKNOWN',c.ended_at=#{now}
        WHERE r.feature IN ('RUBRIC','REVIEW') AND r.status='RUNNING' AND r.lease_until<=#{now}
        """)
    void expire(LocalDateTime now);
}
