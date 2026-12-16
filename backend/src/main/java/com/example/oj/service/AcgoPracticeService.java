package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.common.ErrorCode;
import com.example.oj.entity.ClassGroup;
import com.example.oj.mapper.ClassGroupMapper;
import com.example.oj.utils.UserContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@RequiredArgsConstructor
@Slf4j
public class AcgoPracticeService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String ACTIVE = AcgoTeamService.ACTIVE;
    private final ClassGroupMapper classes;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final AcgoHistoryService history;
    private final ExecutorService queue = Executors.newSingleThreadExecutor();
    private final AtomicBoolean processing = new AtomicBoolean();
    private volatile boolean initialized;
    private volatile boolean historyReady;
    private final HttpClient worker = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    @Value("${ACGO_WORKER_PORT:18766}")
    private int port;
    @Value("${ACGO_WORKER_TOKEN:}")
    private String token;

    public record Snapshot(String groupName, JsonNode members, LocalDateTime capturedAt) {}
    public record Run(String state, int attempts, LocalDateTime nextAt, LocalDateTime finishedAt,
                      String message, Integer completeCount, Integer memberCount) {}
    public record Report(String suffix, boolean enabled, String lastError,
                         LocalDate runningDay, LocalDate day, LocalDate yesterday, Snapshot snapshot, Run run) {}
    private record Tracking(boolean enabled, String error) {}
    private record Job(long id, String suffix, LocalDate day, int attempts, String team, String group) {}

    public String ownClassSuffix(long id) {
        UserContext.requireTeacher();
        ClassGroup group = classes.selectById(id);
        if (group == null || !UserContext.userId().equals(group.getTeacherId()) || !Integer.valueOf(1).equals(group.getStatus())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只能查看自己的有效班级");
        }
        return db.query("""
                SELECT CONCAT('b',b.id) FROM acgo_class_binding b JOIN acgo_teacher_team a
                ON a.team_id=b.team_id AND a.teacher_id=b.teacher_id
                WHERE b.class_id=? AND b.teacher_id=? AND a.state='APPROVED'
                """,(r,i)->r.getString(1),id,UserContext.userId()).stream().findFirst().orElse(null);
    }

    public Report report(long id, LocalDate requested) {
        String suffix = ownClassSuffix(id);
        LocalDate yesterday = LocalDate.now(ZONE).minusDays(1);
        LocalDate day = requested == null ? yesterday : requested;
        if (day.isAfter(yesterday)) throw new BusinessException(ErrorCode.PARAM_ERROR, "只能统计已结束的日期");
        Tracking config = db.query("SELECT enabled,last_error FROM acgo_tracking WHERE class_id=? AND suffix=?",
                (r, i) -> new Tracking(r.getBoolean(1), r.getString(2)), id, suffix).stream().findFirst().orElse(null);
        if (config == null) return new Report(suffix, false, null, null, day, yesterday, null, null);
        Snapshot snapshot = db.query("""
                SELECT group_name,members,captured_at FROM acgo_snapshot
                WHERE class_id=? AND suffix=? AND snapshot_day=?
                """, (r, i) -> {
            try {
                return new Snapshot(r.getString(1), json.readTree(r.getString(2)), r.getObject(3, LocalDateTime.class));
            } catch (IOException ex) {
                throw new BusinessException(ErrorCode.SYSTEM_ERROR, "无法读取练习快照");
            }
        }, id, suffix, day).stream().findFirst().orElse(null);
        Run run = db.query("""
                SELECT state,attempts,next_at,finished_at,message,complete_count,member_count
                FROM acgo_run WHERE class_id=? AND suffix=? AND snapshot_day=?
                """, (r, i) -> new Run(r.getString(1), r.getInt(2), r.getObject(3, LocalDateTime.class),
                r.getObject(4, LocalDateTime.class), r.getString(5), r.getObject(6, Integer.class),
                r.getObject(7, Integer.class)), id, suffix, day).stream().findFirst().orElse(null);
        boolean running = run != null && ("QUEUED".equals(run.state()) || "RUNNING".equals(run.state()));
        return new Report(suffix, config.enabled(), run == null ? config.error() : run.message(),
                running ? day : null, day, yesterday, snapshot, run);
    }

    @Transactional
    public void toggle(long id, boolean enabled) {
        String suffix = ownClassSuffix(id);
        if (suffix == null) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "请先绑定已授权的 ACGO 团队分组");
        }
        db.update("""
                INSERT INTO acgo_tracking(class_id,suffix,enabled,enabled_from)
                VALUES (?,?,?,DATE(UTC_TIMESTAMP()+INTERVAL 8 HOUR))
                ON DUPLICATE KEY UPDATE
                  enabled_from=IF(enabled=1 AND suffix=VALUES(suffix),enabled_from,VALUES(enabled_from)),
                  suffix=?,enabled=?,last_error=NULL
                """, id, suffix, enabled, suffix, enabled);
        db.update("""
                DELETE FROM acgo_run WHERE class_id=? AND (suffix<>? OR ?=0)
                  AND state IN ('QUEUED','RETRY','RUNNING')
                """, id, suffix, enabled);
        String key = id + "-" + suffix;
        if (enabled && history.overview(key).job() == null) {
            history.submit(key, "all");
        }
    }

    public void refresh(long id, LocalDate day) {
        Report state = report(id, day);
        if (!state.enabled()) throw new BusinessException(ErrorCode.PARAM_ERROR, "请先开启班级抓取");
        db.update("""
                INSERT INTO acgo_run(class_id,suffix,snapshot_day,state,next_at)
                VALUES (?,?,?,'QUEUED',?)
                ON DUPLICATE KEY UPDATE
                  attempts=IF(state='RUNNING',attempts,0),
                  next_at=IF(state='RUNNING',next_at,VALUES(next_at)),
                  finished_at=NULL,message=NULL,complete_count=NULL,member_count=NULL,
                  state=IF(state='RUNNING',state,'QUEUED')
                """, id, state.suffix(), state.day(), LocalDateTime.now(ZONE));
        dispatch();
    }

    // A single backend and a single worker share one private Chrome profile per deployment.
    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        schedule();
    }

    @Scheduled(cron = "0 0 * * * *", zone = "Asia/Shanghai")
    public synchronized void schedule() {
        if (!initialized) {
            try {
                db.update("UPDATE acgo_run SET state='QUEUED', next_at=? WHERE state='RUNNING'", LocalDateTime.now(ZONE));
                initialized = true;
            } catch (DataAccessException ex) {
                log.warn("ACGO tasks unavailable. Check database connectivity and apply backend/sql/acgo_migration.sql");
                return;
            }
        }
        if (!historyReady) {
            try {
                history.recover();
                historyReady = true;
            } catch (DataAccessException ex) {
                log.warn("ACGO yearly tasks unavailable. Apply backend/sql/acgo_migration.sql");
            }
        }
        LocalDate today = LocalDate.now(ZONE);
        // Hourly reconciliation includes midnight and catches up after sleep or downtime.
        for (int n = 1; n <= 7; n++) {
            LocalDate day = today.minusDays(n);
            db.update("""
                    INSERT INTO acgo_run(class_id,suffix,snapshot_day,state,next_at)
                    SELECT t.class_id,t.suffix,?,'QUEUED',?
                    """ + ACTIVE + """
                      AND t.enabled_from<=?
                      AND NOT EXISTS (SELECT 1 FROM acgo_snapshot s
                          WHERE s.class_id=t.class_id AND s.suffix=t.suffix AND s.snapshot_day=?)
                    ON DUPLICATE KEY UPDATE attempts=acgo_run.attempts
                    """, day, LocalDateTime.now(ZONE), day, day);
        }
        dispatch();
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    public void dispatch() {
        if (!initialized || !processing.compareAndSet(false, true)) return;
        queue.execute(() -> {
            try {
                while (!Thread.currentThread().isInterrupted() && (runNext() || (historyReady && history.runNext()))) {
                    // Drain serially so two jobs never open the same browser profile.
                }
            } catch (RuntimeException ex) {
                log.error("ACGO queue unavailable", ex);
            } finally {
                processing.set(false);
            }
        });
    }

    private boolean runNext() {
        List<Job> due = db.query("""
                SELECT r.class_id,r.suffix,r.snapshot_day,r.attempts,b.team_id,b.group_id
                """ + AcgoTeamService.JOINS + """
                JOIN acgo_run r ON r.class_id=t.class_id AND r.suffix=t.suffix
                """ + AcgoTeamService.ELIGIBLE + """
                AND r.state IN ('QUEUED','RETRY') AND r.next_at<=?
                ORDER BY r.next_at,r.snapshot_day DESC,r.class_id
                """, (r, i) -> new Job(r.getLong(1), r.getString(2), r.getObject(3, LocalDate.class),
                r.getInt(4) + 1,r.getString(5),r.getString(6)), LocalDateTime.now(ZONE));
        if (due.isEmpty()) return false;
        Job first = due.get(0);
        List<Job> jobs = due.stream().filter(j -> j.day().equals(first.day()) && j.team().equals(first.team()))
                .filter(j -> db.update("""
                        UPDATE acgo_run SET state='RUNNING',attempts=attempts+1,next_at=NULL,message=NULL
                        WHERE class_id=? AND suffix=? AND snapshot_day=? AND state IN ('QUEUED','RETRY')
                        """, j.id(), j.suffix(), j.day()) == 1).toList();
        if (jobs.isEmpty()) return true;
        try {
            collect(jobs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception ex) {
            log.warn("ACGO batch failed: {}", ex.getClass().getSimpleName());
            for (Job job : jobs) finish(job, "FAILED", "无法完成采集，请检查本机采集服务及数据库", null, null);
        }
        return true;
    }

    static LocalDateTime retryAt(String state, int attempts, LocalDateTime now) {
        if (!"FAILED".equals(state) && !"PARTIAL".equals(state)) return null;
        return switch (attempts) {
            case 1 -> now.plusMinutes(5);
            case 2 -> now.plusMinutes(15);
            default -> null;
        };
    }

    private void finish(Job job, String state, String message, Integer complete, Integer total) {
        LocalDateTime now = LocalDateTime.now(ZONE);
        LocalDateTime retry = retryAt(state, job.attempts(), now);
        db.update("""
                UPDATE acgo_run SET state=?,next_at=?,finished_at=?,message=?,complete_count=?,member_count=?
                WHERE class_id=? AND suffix=? AND snapshot_day=? AND state='RUNNING'
                """, retry == null ? state : "RETRY", retry, now, message, complete, total,
                job.id(), job.suffix(), job.day());
        db.update("UPDATE acgo_tracking SET last_error=NULL WHERE class_id=? AND suffix=?", job.id(), job.suffix());
        log.info("ACGO class {} day {} attempt {} result {} complete {}/{} next {}",
                job.id(), job.day(), job.attempts(), state, complete, total, retry);
    }

    private void collect(List<Job> jobs) throws IOException, InterruptedException {
        Job first = jobs.get(0);
        if (token == null || token.length() < 32) {
            for (Job job : jobs) finish(job, "CONFIG", "请配置采集服务的连接密钥", null, null);
            return;
        }
        String groups = jobs.stream().map(Job::group).distinct().collect(java.util.stream.Collectors.joining(","));
        String cache = history.cache(jobs.stream().map(j -> j.id() + "-" + j.suffix()).toList(), first.day());
        URI url = URI.create("http://127.0.0.1:" + port + "/collect/" + first.team() + "~" + groups + "/" + first.day());
        HttpRequest request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(241))
                .header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(cache)).build();
        var response = worker.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() == 401) {
            for (Job job : jobs) finish(job, "CONFIG", "后端与采集服务连接密钥不一致", null, null);
            return;
        }
        if (response.statusCode() != 200) {
            for (Job job : jobs) finish(job, "FAILED", "采集服务超时或正在忙，请稍后再试", null, null);
            return;
        }
        JsonNode responseBody = json.readTree(response.body());
        for (Job job : jobs) {
            JsonNode result = responseBody;
            for (JsonNode item : responseBody.path("batch")) {
                if (job.group().equals(item.path("groupId").asText())) result = item;
            }
            try {
                store(job, result);
            } catch (Exception e) {
                log.warn("ACGO group save failed: {}", e.getClass().getSimpleName());
                finish(job, "FAILED", "班级已变化或保存失败", null, null);
            }
        }
    }

    private void store(Job job, JsonNode result) throws IOException {
        JsonNode members = result.path("members");
        String name = result.path("name").asText("");
        if (result.has("error") || !members.isArray() || !job.group().equals(result.path("groupId").asText())) {
            String state = switch (result.path("code").asText()) {
                case "LOGIN" -> "LOGIN";
                case "CONFIG" -> "CONFIG";
                default -> "FAILED";
            };
            finish(job, state, result.path("error").asText("未读取到匹配的团队分组"), null, null);
            return;
        }

        history.reconcile(job.id() + "-" + job.suffix(), LocalDate.parse(result.path("through").asText()),
                members, result.path("archive"));
        int complete = 0;
        for (JsonNode member : members) {
            if (member.hasNonNull("team") && member.hasNonNull("personal")) complete++;
        }
        boolean partial = complete < members.size();
        String insert = """
                INSERT INTO acgo_snapshot(class_id,suffix,snapshot_day,group_name,members,captured_at)
                SELECT t.class_id,t.suffix,?,?,?,?
                """ + ACTIVE + """
                  AND t.class_id=? AND t.suffix=?
                  AND EXISTS (SELECT 1 FROM acgo_run r WHERE r.class_id=t.class_id AND r.suffix=t.suffix
                        AND r.snapshot_day=? AND r.state='RUNNING')
                """;
        // A failed retry must never overwrite a complete snapshot.
        insert += partial ? " ON DUPLICATE KEY UPDATE captured_at=acgo_snapshot.captured_at"
                : " ON DUPLICATE KEY UPDATE group_name=VALUES(group_name),members=VALUES(members),captured_at=VALUES(captured_at)";
        db.update(insert, job.day(), name, members.toString(), LocalDateTime.now(ZONE),
                job.id(), job.suffix(), job.day());
        finish(job, partial ? "PARTIAL" : "SUCCESS", partial ? "部分来源未读取，已保留已有快照" : null,
                complete, members.size());
    }

    @PreDestroy
    void close() {
        queue.shutdownNow();
    }
}
