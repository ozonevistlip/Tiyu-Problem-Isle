package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.common.ErrorCode;
import com.example.oj.entity.ClassGroup;
import com.example.oj.mapper.ClassGroupMapper;
import com.example.oj.utils.UserContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
    private final AcgoSyncService sync;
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
    private record Job(long id, String suffix, LocalDate day, int attempts, String team, String group, boolean repair, String member) {
        long binding() { return Long.parseLong(suffix.substring(1)); }
    }

    public String readableClassSuffix(long id) {
        boolean admin = "SUPER_ADMIN".equals(UserContext.role());
        if (!admin) UserContext.requireTeacher();
        ClassGroup group = classes.selectById(id);
        if (group == null || (!admin && (!UserContext.userId().equals(group.getTeacherId()) || !Integer.valueOf(1).equals(group.getStatus())))) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "只能查看自己的有效班级");
        }
        return db.query("""
                SELECT CONCAT('b',b.id) FROM acgo_class_binding b JOIN acgo_teacher_team a
                ON a.team_id=b.team_id AND a.teacher_id=b.teacher_id
                WHERE b.class_id=? AND b.teacher_id=? AND a.state='APPROVED'
                """,(r,i)->r.getString(1),id,group.getTeacherId()).stream().findFirst().orElse(null);
    }

    public Report report(long id, LocalDate requested) {
        String suffix = readableClassSuffix(id);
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
                return new Snapshot(r.getString(1), sync.visibleMembers(Long.parseLong(suffix.substring(1)),json.readTree(r.getString(2)),"id"), r.getObject(3, LocalDateTime.class));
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
        UserContext.requireTeacher();
        String suffix = readableClassSuffix(id);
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
        if (!enabled) db.update("DELETE FROM acgo_sync_repair WHERE binding_id=?",Long.parseLong(suffix.substring(1)));
        if (enabled) {
            // First sync runs through yesterday. Previously covered students use local data.
            db.update("""
                    INSERT INTO acgo_run(class_id,suffix,snapshot_day,state,next_at)
                    VALUES(?,?,?,'QUEUED',?)
                    ON DUPLICATE KEY UPDATE state=IF(state='RUNNING',state,'QUEUED'),
                      attempts=IF(state='RUNNING',attempts,0),next_at=IF(state='RUNNING',next_at,VALUES(next_at))
                    """,id,suffix,LocalDate.now(ZONE).minusDays(1),LocalDateTime.now(ZONE));
        }
    }

    public void refresh(long id, LocalDate day) { refresh(id,day,null); }

    @Transactional
    public void refresh(long id, LocalDate day, String member) {
        UserContext.requireTeacher();
        Report state = report(id, day);
        if (!state.enabled()) throw new BusinessException(ErrorCode.PARAM_ERROR, "请先开启班级抓取");
        if (state.runningDay()!=null) return;
        if (sync.settings().blocked()) throw new BusinessException(ErrorCode.PARAM_ERROR,"采集已暂停，请联系管理员");
        if (member!=null && history.overview(id+"-"+state.suffix()).members().stream().noneMatch(m->m.id().equals(member)))
            throw new BusinessException(ErrorCode.PARAM_ERROR,"请从当前班级名单选择学生");
        db.update("""
                INSERT INTO acgo_sync_repair(binding_id,target_day,member_id) VALUES (?,?,?)
                ON DUPLICATE KEY UPDATE member_id=VALUES(member_id),failures=NULL
                """,Long.parseLong(state.suffix().substring(1)),state.day(),member);
        db.update("""
                INSERT INTO acgo_run(class_id,suffix,snapshot_day,state,next_at)
                VALUES (?,?,?,'QUEUED',?)
                ON DUPLICATE KEY UPDATE
                  attempts=IF(state='RUNNING',attempts,0),
                  next_at=IF(state='RUNNING',next_at,VALUES(next_at)),
                  finished_at=NULL,message=NULL,complete_count=NULL,member_count=NULL,
                  state=IF(state='RUNNING',state,'QUEUED')
                """, id, state.suffix(), state.day(), LocalDateTime.now(ZONE));
        // The periodic dispatcher sees this row after the transaction commits.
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
                db.update("UPDATE acgo_sync_log SET state='FAILED',finished_at=?,message='采集服务重启' WHERE state='RUNNING'", LocalDateTime.now(ZONE));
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
        // The hourly Shanghai trigger includes 02:00. Startup and later ticks catch missed runs.
        try {
            schedulePapers(LocalDateTime.now(ZONE));
        } catch (DataAccessException e) {
            log.warn("ACGO paper schedule unavailable. Apply backend/sql/acgo_papers_migration.sql");
        }
        dispatch();
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    public void dispatch() {
        if (!initialized || processing.get() || sync.settings().blocked() || !processing.compareAndSet(false, true)) return;
        queue.execute(() -> {
            try {
                while (!Thread.currentThread().isInterrupted() && !sync.settings().blocked() && (runNext() || (historyReady && history.runNext()))) {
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
                SELECT r.class_id,r.suffix,r.snapshot_day,r.attempts,b.team_id,b.group_id,f.binding_id,f.member_id
                """ + AcgoTeamService.JOINS + """
                JOIN acgo_run r ON r.class_id=t.class_id AND r.suffix=t.suffix
                LEFT JOIN acgo_sync_repair f ON f.binding_id=b.id AND f.target_day=r.snapshot_day
                """ + AcgoTeamService.ELIGIBLE + """
                AND r.state IN ('QUEUED','RETRY') AND r.next_at<=?
                ORDER BY r.next_at,r.snapshot_day DESC,r.class_id
                """, (r, i) -> new Job(r.getLong(1), r.getString(2), r.getObject(3, LocalDate.class),
                r.getInt(4) + 1,r.getString(5),r.getString(6),r.getObject(7)!=null,r.getString(8)), LocalDateTime.now(ZONE));
        if (due.isEmpty()) return false;
        Job first = due.get(0);
        List<Job> jobs = due.stream().filter(j -> j.day().equals(first.day()) && j.team().equals(first.team()) && (first.repair() ? j.id()==first.id() : !j.repair()))
                .filter(j -> db.update("""
                        UPDATE acgo_run SET state='RUNNING',attempts=attempts+1,next_at=NULL,message=NULL
                        WHERE class_id=? AND suffix=? AND snapshot_day=? AND state IN ('QUEUED','RETRY')
                        """, j.id(), j.suffix(), j.day()) == 1).toList();
        if (jobs.isEmpty()) return true;
        long logId = sync.begin(first.suffix(),"practice",first.day());
        var stats = json.createObjectNode();
        try {
            collect(jobs,stats);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception ex) {
            log.warn("ACGO batch failed: {}", ex.getClass().getSimpleName());
            for (Job job : jobs) finish(job, "FAILED", "无法完成采集，请检查本机采集服务及数据库", null, null);
        } finally {
            String state = stats.path("state").asText("FAILED");
            sync.finish(logId,state,stats.path("message").asText(null),stats,stats.path("additions").asInt());
        }
        return true;
    }

    static LocalDateTime retryAt(String state, int attempts, LocalDateTime now) {
        if (!"FAILED".equals(state) && !"PARTIAL".equals(state)) return null;
        return switch (attempts) {
            case 1 -> now.plusMinutes(15);
            case 2 -> now.plusMinutes(60);
            default -> null;
        };
    }

    private void finish(Job job, String state, String message, Integer complete, Integer total) {
        LocalDateTime now = LocalDateTime.now(ZONE);
        LocalDateTime retry = retryAt(state, job.attempts(), now);
        if (job.repair() && retry == null && !"LOGIN".equals(state)) {
            db.update("DELETE FROM acgo_sync_repair WHERE binding_id=? AND target_day=?",job.binding(),job.day());
        }
        db.update("""
                UPDATE acgo_run SET state=?,next_at=?,finished_at=?,message=?,complete_count=?,member_count=?
                WHERE class_id=? AND suffix=? AND snapshot_day=? AND state='RUNNING'
                """, retry == null ? state : "RETRY", retry, now, message, complete, total,
                job.id(), job.suffix(), job.day());
        db.update("UPDATE acgo_tracking SET last_error=NULL WHERE class_id=? AND suffix=?", job.id(), job.suffix());
        log.info("ACGO class {} day {} attempt {} result {} complete {}/{} next {}",
                job.id(), job.day(), job.attempts(), state, complete, total, retry);
    }

    private void collect(List<Job> jobs, ObjectNode stats) throws IOException, InterruptedException {
        Job first = jobs.get(0);
        if (token == null || token.length() < 32) {
            for (Job job : jobs) finish(job, "CONFIG", "请配置采集服务的连接密钥", null, null);
            return;
        }
        String groups = jobs.stream().map(Job::group).distinct().collect(java.util.stream.Collectors.joining(","));
        var cache = sync.plan(first.team(),first.day(),false,first.repair(),jobs.stream().map(Job::binding).toList());
        if (first.member()!=null) cache.put("member",first.member());
        URI url = URI.create("http://127.0.0.1:" + port + "/collect/" + first.team() + "~" + groups + "/" + first.day());
        HttpRequest request = HttpRequest.newBuilder(url).timeout(Duration.ofMinutes(241))
                .header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(cache.toString())).build();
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
        sync.checkFailure(responseBody);
        if (responseBody.path("stats") instanceof ObjectNode metrics) stats.setAll(metrics);
        stats.put("state","SUCCESS");
        if (responseBody.has("homework")) sync.homework(first.team(),responseBody.get("homework"));
        for (Job job : jobs) {
            JsonNode result = responseBody;
            for (JsonNode item : responseBody.path("batch")) {
                if (job.group().equals(item.path("groupId").asText())) result = item;
            }
            try {
                store(job, result, cache, stats);
            } catch (Exception e) {
                log.warn("ACGO group save failed: {}", e.getClass().getSimpleName());
                stats.put("state","FAILED").put("message","班级已变化或保存失败");
                finish(job, "FAILED", "班级已变化或保存失败", null, null);
            }
        }
    }

    private void store(Job job, JsonNode result, ObjectNode plan, ObjectNode stats) throws IOException {
        JsonNode members = result.path("members");
        String name = result.path("name").asText("");
        if (result.has("error") || !members.isArray() || !job.group().equals(result.path("groupId").asText())) {
            String state = switch (result.path("code").asText()) {
                case "LOGIN" -> "LOGIN";
                case "CONFIG" -> "CONFIG";
                default -> "FAILED";
            };
            stats.put("state",state).put("message",result.path("error").asText());
            finish(job, state, result.path("error").asText("未读取到匹配的团队分组"), null, null);
            return;
        }

        if (!job.day().toString().equals(result.path("through").asText())) throw new IOException("worker version mismatch");
        var batch = sync.practice(job.binding(),job.team(),job.day(),result,plan);
        stats.put("additions",stats.path("additions").asInt()+batch.additions());
        LocalDate through = job.day();
        for (var student : batch.archive()) {
            for (var record : student.path("records")) {
                LocalDate recorded = LocalDate.parse(record.path("day").asText());
                if (recorded.isAfter(through)) through = recorded;
            }
        }
        history.reconcile(job.id() + "-" + job.suffix(), through, members, batch.archive());
        int complete = 0;
        for (JsonNode member : members) {
            if (member.hasNonNull("team") && member.hasNonNull("personal")) complete++;
        }
        boolean partial = complete < members.size();
        if (partial) stats.put("state","PARTIAL").put("message","部分学生来源缺失");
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

    // Use the same Chrome queue as daily and history jobs. A rebind always gets a new ID.
    private final Set<Long> pendingPapers = ConcurrentHashMap.newKeySet();

    private static final String PAPER_BINDINGS = """
            FROM acgo_class_binding b
            JOIN acgo_teacher_team a ON a.teacher_id=b.teacher_id AND a.team_id=b.team_id
            JOIN class_group c ON c.id=b.class_id AND c.teacher_id=b.teacher_id
            JOIN `user` u ON u.id=c.teacher_id
            LEFT JOIN acgo_paper_schedule p ON p.binding_id=b.id
            LEFT JOIN acgo_tracking t ON t.class_id=b.class_id AND t.suffix=CONCAT('b',b.id)
            LEFT JOIN acgo_paper_snapshot s ON s.binding_id=b.id
            """;
    private static final String PAPER_ACTIVE = """
            WHERE a.state='APPROVED' AND c.status=1 AND u.status=1 AND u.role='teacher'
            """;
    private static final String PAPER_ENABLED = "COALESCE(p.enabled,t.enabled,0)";
    private static final String PAPER_DUE = " AND " + PAPER_ENABLED + "=1 AND (s.captured_at IS NULL OR s.captured_at<?)";

    void schedulePapers(LocalDateTime now) {
        LocalDateTime scheduledAt = now.toLocalDate().atTime(2, 0);
        if (now.isBefore(scheduledAt) || token == null || token.length() < 32 || sync.settings().blocked()) return;
        List<Long> due = db.queryForList("SELECT b.id " + PAPER_BINDINGS + PAPER_ACTIVE + PAPER_DUE
                + " ORDER BY b.id", Long.class, scheduledAt);
        for (long binding : due) {
            if (retryPapers(binding,now)) enqueuePapers(binding,scheduledAt,null,null);
        }
    }

    private boolean retryPapers(long binding, LocalDateTime now) {
        var attempts = db.query("""
                SELECT finished_at FROM acgo_sync_log WHERE scope_key=? AND kind='papers'
                AND target_day=? AND state IN ('FAILED','PARTIAL') ORDER BY id DESC LIMIT 3
                """,(rs,i)->rs.getObject(1,LocalDateTime.class),"b"+binding,now.toLocalDate().minusDays(1));
        if (attempts.isEmpty()) return true;
        LocalDateTime retry = retryAt("FAILED", attempts.size(), attempts.get(0));
        return retry != null && !now.isBefore(retry);
    }

    @Scheduled(fixedDelay=60000, initialDelay=60000)
    public void retryPaperTasks() {
        if (initialized) schedulePapers(LocalDateTime.now(ZONE));
    }

    public void togglePapers(long classId, boolean enabled) {
        UserContext.requireTeacher();
        String suffix = readableClassSuffix(classId);
        if (suffix == null) throw new BusinessException(ErrorCode.PARAM_ERROR, "请先关联已授权的 ACGO 分组");
        db.update("""
                INSERT INTO acgo_paper_schedule(binding_id,enabled) VALUES (?,?)
                ON DUPLICATE KEY UPDATE enabled=VALUES(enabled)
                """, Long.parseLong(suffix.substring(1)), enabled);
    }

    public record PaperReport(boolean bound, boolean running, boolean enabled, LocalDateTime capturedAt,
                              JsonNode snapshot, String error, JsonNode roster) {}

    public PaperReport papers(long classId) {
        String suffix = readableClassSuffix(classId);
        if (suffix == null) return new PaperReport(false, false, false, null, null, null, null);
        long binding = Long.parseLong(suffix.substring(1));
        boolean running = pendingPapers.contains(binding);
        return db.query("SELECT s.payload,s.captured_at,s.last_error," + PAPER_ENABLED
                        + ",(SELECT members FROM acgo_sync_roster WHERE binding_id=b.id) " + PAPER_BINDINGS
                        + " WHERE b.id=? AND a.state='APPROVED'",
                (rs, i) -> {
                    String raw = rs.getString(1);
                    try {
                        return new PaperReport(true, running, rs.getBoolean(4), rs.getObject(2, LocalDateTime.class),
                                raw == null ? null : sync.visiblePapers(binding,(ObjectNode)json.readTree(raw)), running ? null : rs.getString(3),
                                rs.getString(5) == null ? null : json.readTree(rs.getString(5)));
                    } catch (IOException e) {
                        throw new BusinessException(ErrorCode.SYSTEM_ERROR, "试卷记录无法读取");
                    }
                }, binding).stream().findFirst().orElse(new PaperReport(false, false, false, null, null, null, null));
    }

    public void refreshPapers(long classId) { refreshPapers(classId,null,null); }

    public void refreshPapers(long classId, LocalDate day, String member) {
        UserContext.requireTeacher();
        String suffix = readableClassSuffix(classId);
        if (suffix == null) throw new BusinessException(ErrorCode.PARAM_ERROR, "请先关联已授权的 ACGO 分组");
        if (token == null || token.length() < 32) throw new BusinessException(ErrorCode.SYSTEM_ERROR, "未配置采集服务密钥");
        if (day != null && !day.isBefore(LocalDate.now(ZONE))) throw new BusinessException(ErrorCode.PARAM_ERROR,"仅可核对已结束的日期");
        if (member != null && !member.matches("[1-9][0-9]{0,23}")) throw new BusinessException(ErrorCode.PARAM_ERROR,"无效成员");
        if (sync.settings().blocked()) throw new BusinessException(ErrorCode.PARAM_ERROR,"采集已暂停，请联系管理员");
        enqueuePapers(Long.parseLong(suffix.substring(1)), null,day,member);
    }

    private void enqueuePapers(long binding, LocalDateTime scheduledAt, LocalDate repair, String member) {
        if (!pendingPapers.add(binding)) {
            if (scheduledAt == null) throw new BusinessException(ErrorCode.PARAM_ERROR,"本班已有做卷更新任务，请稍后再试");
            return;
        }
        queue.execute(() -> {
            try {
                if (!sync.settings().blocked()) collectPapers(binding,scheduledAt,repair,member);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.warn("ACGO paper collection failed: {}", e.getClass().getSimpleName());
                paperFailure(binding, "试卷查询失败，请检查采集服务、登录状态和数据库");
            } finally {
                pendingPapers.remove(binding);
            }
        });
    }

    private void paperFailure(long binding, String error) {
        db.update("""
                INSERT INTO acgo_paper_snapshot(binding_id,last_error)
                SELECT id,? FROM acgo_class_binding WHERE id=?
                ON DUPLICATE KEY UPDATE last_error=VALUES(last_error)
                """, error, binding);
    }

    private void collectPapers(long binding, LocalDateTime scheduledAt, LocalDate repair, String member) throws IOException, InterruptedException {
        // Settings, binding and last successful refresh may change while Chrome is busy.
        String sql = "SELECT CONCAT(b.team_id,'~',b.group_id) " + PAPER_BINDINGS + PAPER_ACTIVE + " AND b.id=?";
        String group = db.queryForList(scheduledAt == null ? sql : sql + PAPER_DUE, String.class,
                scheduledAt == null ? new Object[]{binding} : new Object[]{binding, scheduledAt}).stream().findFirst().orElse(null);
        if (group == null) return;
        LocalDate day = repair != null ? repair : scheduledAt == null ? LocalDate.now(ZONE) : scheduledAt.toLocalDate().minusDays(1);
        long logId = sync.begin("b"+binding,repair != null || scheduledAt == null ? "manual-paper" : "papers",day);
        var stats = json.createObjectNode();
        try {
            capturePapers(binding,group,day,repair != null,member,stats);
        } finally {
            sync.finish(logId,stats.path("state").asText("FAILED"),stats.path("message").asText(null),stats,stats.path("additions").asInt());
        }
    }

    private void capturePapers(long binding,String group,LocalDate day,boolean repair,String member,ObjectNode stats)
            throws IOException, InterruptedException {
        var plan = sync.plan(group.split("~")[0],day,true,repair,List.of(binding));
        if (member != null) plan.put("member",member);
        URI uri = URI.create("http://127.0.0.1:" + port + "/papers/" + group);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(241))
                .header("Authorization", "Bearer " + token).POST(HttpRequest.BodyPublishers.ofString(plan.toString())).build();
        var response = worker.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            paperFailure(binding, response.statusCode() == 409 ? "采集服务忙，请稍后重试" : "请检查采集服务版本及连接配置");
            return;
        }
        ObjectNode data = (ObjectNode)json.readTree(response.body());
        sync.checkFailure(data);
        if (data.path("stats") instanceof ObjectNode metrics) stats.setAll(metrics);
        if (data.has("error")) {
            stats.put("message",data.path("error").asText());
            paperFailure(binding, data.path("error").asText());
            return;
        }
        if (!data.path("papers").isArray() || !data.path("missing").isArray() ||
                data.path("memberCount").asInt(-1) < 0) throw new IOException("Invalid paper response");
        for (JsonNode row : data.path("papers")) {
            if (!Set.of("GESP", "CSP-J/S").contains(row.path("matchSourceName").asText()) ||
                    !row.path("userId").asText().matches("[1-9][0-9]{0,23}") ||
                    row.path("attendNo").asText().isBlank() || row.path("submitTime").asText().isBlank())
                throw new IOException("Invalid paper row");
        }
        stats.put("additions",sync.papers(binding,data,plan));
        boolean partial = !data.path("missing").isEmpty();
        if (member != null) {
            // A targeted refresh says nothing about other students' earlier failures.
            String prior = db.query("SELECT payload->'$.missing' FROM acgo_paper_snapshot WHERE binding_id=?",
                    rs -> rs.next() ? rs.getString(1) : null, binding);
            if (prior != null) {
                Set<String> current = new HashSet<>();
                for (var student : data.path("roster")) current.add(student.path("id").asText());
                for (var id : json.readTree(prior)) {
                    if (!member.equals(id.asText()) && current.contains(id.asText())) data.withArray("missing").add(id);
                }
            }
        }
        stats.put("state",partial ? "PARTIAL" : "SUCCESS");
        if (partial) stats.put("message","部分赛项未读取，已保留原记录");
        db.update("""
                INSERT INTO acgo_paper_snapshot(binding_id,payload,captured_at,last_error)
                SELECT id,?,?,? FROM acgo_class_binding WHERE id=?
                ON DUPLICATE KEY UPDATE payload=VALUES(payload),captured_at=IFNULL(VALUES(captured_at),captured_at),last_error=VALUES(last_error)
                """, data.toString(), partial || repair || member != null ? null : LocalDateTime.now(ZONE),stats.path("message").asText(null),binding);
    }

    @PreDestroy
    void close() {
        queue.shutdownNow();
    }
}
