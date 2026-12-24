package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class AcgoHistoryService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final AcgoSyncService sync;
    private final HttpClient worker = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Value("${ACGO_WORKER_PORT:18766}")
    private int port;
    @Value("${ACGO_WORKER_TOKEN:}")
    private String token;

    public record Period(LocalDate from, LocalDate through) {}
    public record ResultRow(LocalDate from, LocalDate through, LocalDateTime capturedAt,
                            Integer personal, Integer team, int submissions, int tried, int solved, int activeDays) {}
    public record Member(String id, String nickname, String remark, ResultRow result) {}
    public record Status(String target, String state, Period period, LocalDateTime startedAt,
                         LocalDateTime finishedAt, Integer total, int processed, int incomplete, String message) {}
    public record Overview(Period period, Status job, List<Member> members) {}
    private record Task(String key, String target, Period period) {}

    static Period allTime(LocalDate today) {
        return new Period(LocalDate.of(1970, 1, 1), today);
    }

    private JsonNode parse(String raw) {
        try {
            return raw == null ? json.createArrayNode() : json.readTree(raw);
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "通过记录数据读取失败");
        }
    }

    public Overview overview(String key) {
        Period current = allTime(LocalDate.now(ZONE));
        return db.query("SELECT * FROM acgo_history_job WHERE scope_key=?", rs -> {
            if (!rs.next()) return new Overview(current, null, List.of());
            Status job = new Status(rs.getString("target"), rs.getString("state"),
                    new Period(rs.getObject("from_day", LocalDate.class), rs.getObject("until_day", LocalDate.class)),
                    rs.getObject("started_at", LocalDateTime.class), rs.getObject("finished_at", LocalDateTime.class),
                    rs.getObject("total", Integer.class), rs.getInt("processed"), rs.getInt("incomplete"), rs.getString("message"));
            Map<String, ResultRow> summaries = new HashMap<>();
            db.query("""
                    SELECT member_id,from_day,until_day,captured_at,personal,team,submissions,tried,solved,active_days
                    FROM acgo_pass_member WHERE scope_key=?
                    """, r -> {
                summaries.put(r.getString(1), new ResultRow(r.getObject(2, LocalDate.class), r.getObject(3, LocalDate.class),
                        r.getObject(4, LocalDateTime.class), r.getObject(5, Integer.class), r.getObject(6, Integer.class),
                        r.getInt(7), r.getInt(8), r.getInt(9), r.getInt(10)));
            }, key);
            List<Member> members = new ArrayList<>();
            for (JsonNode m : parse(rs.getString("roster"))) {
                String id = m.path("id").asText();
                members.add(new Member(id, m.path("nickname").asText(), m.path("remark").asText(), summaries.get(id)));
            }
            return new Overview(current, job, members);
        }, key);
    }

    public record Weekly(LocalDate start, LocalDateTime end, List<WeeklyMember> members) {}
    public record WeeklyMember(String id, String nickname, String remark, LocalDateTime capturedAt,
                               Integer personal, Integer homework, int solved, int days, List<JsonNode> records) {}

    static LocalDate weekStart(LocalDateTime end, int weekday) {
        // A midnight sync on the chosen day should cover the previous week.
        return end.toLocalDate().with(java.time.temporal.TemporalAdjusters.previous(java.time.DayOfWeek.of(weekday)));
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public Weekly weekly(String key, int weekday) {
        if (weekday < 1 || weekday > 7) throw new BusinessException(ErrorCode.PARAM_ERROR, "请选择周一至周日");
        List<Member> roster = overview(key).members();
        LocalDateTime end = roster.stream().map(Member::result).filter(Objects::nonNull)
                .map(ResultRow::capturedAt).max(LocalDateTime::compareTo).orElse(null);
        if (end == null) return new Weekly(null, null, List.of());
        LocalDate start = weekStart(end, weekday);
        Map<String, Member> current = new HashMap<>();
        for (Member member : roster) current.put(member.id(), member);
        Map<String, WeeklyMember> rows = new HashMap<>();
        db.query("SELECT member_id,records FROM acgo_pass_member WHERE scope_key=? AND captured_at>=?", r -> {
            Member member = current.get(r.getString(1));
            if (member != null) rows.put(member.id(), summarizeWeek(member, start, parse(r.getString(2))));
        }, key, start.atStartOfDay());
        return new Weekly(start, end, roster.stream().map(m -> rows.getOrDefault(m.id(),
                new WeeklyMember(m.id(), m.nickname(), m.remark(), m.result()==null ? null : m.result().capturedAt(),
                        null, null, 0, 0, List.of()))).toList());
    }

    static WeeklyMember summarizeWeek(Member member, LocalDate start, JsonNode history) {
        ResultRow result = member.result();
        var records = new ArrayList<JsonNode>();
        Set<String> questions = new HashSet<>(), days = new HashSet<>();
        int personal = 0, homework = 0;
        String lower = start.toString();
        String upper = result.capturedAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        for (JsonNode r : history) {
            String day = r.path("day").asText();
            if (day.compareTo(lower) < 0 || (day + " " + r.path("time").asText()).compareTo(upper) > 0) continue;
            records.add(r);
            questions.add(r.path("question").asText());
            days.add(day);
            String source = r.path("source").asText();
            if (source.contains("个人")) personal++;
            if (source.contains("作业")) homework++;
        }
        return new WeeklyMember(member.id(), member.nickname(), member.remark(), result.capturedAt(),
                result.personal()==null ? null : personal, result.team()==null ? null : homework,
                questions.size(), days.size(), records);
    }

    public JsonNode details(String key, String id) {
        if (overview(key).members().stream().noneMatch(member -> member.id().equals(id))) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "成员不在当前名单中");
        }
        return db.query("SELECT records FROM acgo_pass_member WHERE scope_key=? AND member_id=?",
                (r, i) -> parse(r.getString(1)), key, id).stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "该成员尚无通过记录记录"));
    }

    public synchronized void submit(String key, String target) {
        Overview view = overview(key);
        if (view.job() != null && Set.of("RUNNING", "QUEUED").contains(view.job().state())) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "已有任务正在执行，请等待完成");
        }
        if (!"all".equals(target) && !"roster".equals(target) &&
                (target == null || !target.matches("[1-9][0-9]{0,23}") ||
                view.members().stream().noneMatch(member -> member.id().equals(target)))) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "请先刷新名单并选择其中一名成员");
        }
        db.update("""
                INSERT INTO acgo_history_job(scope_key,target,from_day,until_day,state,started_at)
                VALUES (?,?,?,?,'QUEUED',?)
                ON DUPLICATE KEY UPDATE target=VALUES(target),from_day=VALUES(from_day),until_day=VALUES(until_day),
                  state='QUEUED',started_at=VALUES(started_at),finished_at=NULL,total=NULL,processed=0,incomplete=0,message=NULL
                """, key, target, view.period().from(), view.period().through(), LocalDateTime.now(ZONE));
    }

    void recover() {
        db.update("""
                UPDATE acgo_history_job SET state='FAILED',message='任务因服务重启中断，已保留完成的成员，请重新抓取',finished_at=?
                WHERE state='RUNNING'
                """, LocalDateTime.now(ZONE));
    }

    boolean runNext() {
        List<Task> tasks = db.query("""
                SELECT scope_key,target,from_day,until_day FROM acgo_history_job
                WHERE state='QUEUED' ORDER BY started_at LIMIT 1
                """, (r, i) -> new Task(r.getString(1), r.getString(2),
                new Period(r.getObject(3, LocalDate.class), r.getObject(4, LocalDate.class))));
        if (tasks.isEmpty()) return false;
        Task task = tasks.get(0);
        if (db.update("UPDATE acgo_history_job SET state='RUNNING' WHERE scope_key=? AND state='QUEUED'", task.key()) == 0) return true;
        long logId = sync.begin(task.key(),"history",task.period().through());
        try {
            if (!active(task.key())) {
                finish(task, "FAILED", "班级已停用或分组已变化");
            } else {
                collect(task, logId);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception ex) {
            log.warn("ACGO history failed: {}", ex.getClass().getSimpleName());
            finish(task, "FAILED", "通过记录采集中断，已保留完成的成员。请检查采集服务后重试");
        } finally {
            db.update("""
                    UPDATE acgo_sync_log l JOIN acgo_history_job h ON l.scope_key=h.scope_key
                    SET l.finished_at=?,l.state=h.state,l.message=h.message WHERE l.id=?
                    """, LocalDateTime.now(ZONE),logId);
        }
        return true;
    }

    public String adminScope(String teamId) {
        if (teamId == null || !teamId.matches("[1-9][0-9]{0,23}") || !active("team:" + teamId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "团队尚未授权");
        }
        return "team:" + teamId;
    }

    private boolean active(String key) {
        if (key.startsWith("team:")) return db.queryForObject(
                "SELECT COUNT(*) FROM acgo_teacher_team WHERE team_id=? AND state='APPROVED'",
                Integer.class, key.substring(5)) > 0;
        return db.queryForObject("SELECT COUNT(*) " + AcgoTeamService.ACTIVE +
                " AND CONCAT(t.class_id,'-',t.suffix)=?", Integer.class, key) == 1;
    }

    private String workerScope(String key) {
        if (key.startsWith("team:")) return key.substring(5) + "~all";
        return db.queryForObject("SELECT CONCAT(b.team_id,'~',b.group_id) " + AcgoTeamService.ACTIVE +
                " AND CONCAT(t.class_id,'-',t.suffix)=?", String.class, key);
    }

    private void finish(Task task, String state, String message) {
        db.update("UPDATE acgo_history_job SET state=?,message=?,finished_at=? WHERE scope_key=?",
                state, message, LocalDateTime.now(ZONE), task.key());
    }

    private void collect(Task task, long logId) throws IOException, InterruptedException {
        String scope = workerScope(task.key());
        String team = scope.split("~")[0];
        var plan = sync.plan(team,task.period().through(),false,true,List.of());
        plan.remove(List.of("day","progress","homework"));
        String path = "/history/" + scope + "/" + task.period().from() + "/" + task.period().through() + "/" + task.target();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofMinutes(241)).header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(plan.toString())).build();
        var response = worker.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            if (response.statusCode() != 200) {
                finish(task, "FAILED", "采集服务未就绪，请检查版本和连接配置（HTTP " + response.statusCode() + "）");
                return;
            }
            Set<String> remaining = new HashSet<>();
            boolean haveRoster = false;
            int incomplete = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                JsonNode event = json.readTree(line);
                if (event.has("error")) {
                    sync.checkFailure(event);
                    finish(task, "FAILED", event.get("error").asText());
                    return;
                }
                if (!active(task.key())) {
                    finish(task, "FAILED", "班级已停用或分组已变化");
                    return;
                }
                if (event.path("roster").isArray() && !haveRoster) {
                    JsonNode roster = event.get("roster");
                    for (JsonNode item : roster) {
                        String id = item.path("id").asText();
                        if (!id.matches("[1-9][0-9]{0,23}") || !remaining.add(id)) throw new IOException("invalid roster");
                    }
                    if (!task.target().equals("all")) remaining.removeIf(id -> !task.target().equals(id));
                    db.update("UPDATE acgo_history_job SET roster=?,total=? WHERE scope_key=?",
                            roster.toString(), remaining.size(), task.key());
                    if (!task.key().startsWith("team:")) {
                        sync.roster(Long.parseLong(task.key().split("-b")[1]),event.path("name").asText(),roster,
                                LocalDate.parse(plan.path("today").asText()));
                    }
                    haveRoster = true;
                } else if (event.has("member") && haveRoster) {
                    JsonNode member = event.get("member");
                    if (!remaining.remove(member.path("id").asText())) throw new IOException("unexpected member");
                    if (!save(task, member)) incomplete++;
                    sync.seed(team,member,task.period().through());
                    db.update("UPDATE acgo_history_job SET processed=processed+1,incomplete=? WHERE scope_key=?",
                            incomplete, task.key());
                } else if (event.path("done").asBoolean() && haveRoster && remaining.isEmpty()) {
                    sync.finish(logId,"SUCCESS",null,event.path("stats"),0);
                    finish(task, incomplete == 0 ? "SUCCESS" : "PARTIAL",
                            incomplete == 0 ? null : "部分来源未读到，已保留原有完整记录，可单独重抓");
                    return;
                } else throw new IOException("invalid history stream");
            }
            throw new IOException("history stream interrupted");
        }
    }

    // Daily and manual jobs share the same serial worker. Leave queued manual jobs intact.
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void reconcile(String key, LocalDate through, JsonNode members, JsonNode archive) throws IOException {
        if (!archive.isArray() || archive.size() != members.size() || !active(key)) {
            throw new IOException("invalid archive");
        }
        var roster = json.createArrayNode();
        Set<String> ids = new HashSet<>();
        for (JsonNode member : members) {
            String id = member.path("id").asText();
            if (!id.matches("[1-9][0-9]{0,23}") || !ids.add(id)) throw new IOException("invalid roster");
            roster.addObject().put("id", id).put("nickname", member.path("nickname").asText())
                    .put("remark", member.path("remark").asText());
        }
        Task task = new Task(key, "all", allTime(through));
        var now = LocalDateTime.now(ZONE);
        db.update("""
                INSERT INTO acgo_history_job(scope_key,target,from_day,until_day,state,started_at,finished_at,roster)
                VALUES (?,'all',?,?,'SUCCESS',?,?,?)
                ON DUPLICATE KEY UPDATE roster=VALUES(roster)
                """, key, task.period().from(), through, now, now, roster.toString());
        int incomplete = 0;
        for (JsonNode member : archive) {
            if (!ids.remove(member.path("id").asText())) throw new IOException("unexpected member");
            if (!save(task, member)) incomplete++;
        }
        db.update("""
                UPDATE acgo_history_job SET target='all',from_day=?,until_day=?,state=?,started_at=?,finished_at=?,
                total=?,processed=?,incomplete=?,message=? WHERE scope_key=? AND state NOT IN ('QUEUED','RUNNING')
                """, task.period().from(), through, incomplete > 0 ? "PARTIAL" : "SUCCESS", now, now,
                archive.size(), archive.size(), incomplete, incomplete > 0 ? "部分来源未读取，已保留已有结果" : null, key);
    }

    private boolean save(Task task, JsonNode m) throws IOException {
        boolean complete = m.hasNonNull("personal") && m.hasNonNull("team");
        if (!m.hasNonNull("personal") && !m.hasNonNull("team")) return false;
        JsonNode records = m.path("records");
        if (!records.isArray()) throw new IOException("missing records");
        Set<LocalDate> days = new HashSet<>();
        Set<String> submissions = new HashSet<>(), questions = new HashSet<>();
        for (JsonNode record : records) {
            LocalDate day = LocalDate.parse(record.path("day").asText());
            if (day.isBefore(task.period().from()) || day.isAfter(task.period().through())) throw new IOException("invalid date");
            if (!record.path("passed").asBoolean() || !record.path("id").asText().matches("[0-9]+")
                    || !submissions.add(record.path("id").asText()) || !record.path("question").asText().matches("[0-9]+")) {
                throw new IOException("invalid accepted submission");
            }
            questions.add(record.path("question").asText());
            days.add(day);
        }
        List<Object[]> topics = new ArrayList<>();
        Set<String> known = new HashSet<>();
        for (JsonNode r : records) {
            String q = r.path("question").asText();
            if (r.path("tags").isArray() && !r.path("tags").isEmpty() && !r.path("cached").asBoolean() && known.add(q)) {
                topics.add(new Object[]{q,r.path("tags").toString()});
            }
        }
        if (!topics.isEmpty()) db.batchUpdate("""
                INSERT INTO acgo_question(question_id,tags,updated_at) VALUES (?,?,NOW())
                ON DUPLICATE KEY UPDATE tags=VALUES(tags),updated_at=NOW()
                """, topics);
        String insert = """
                INSERT INTO acgo_pass_member
                (scope_key,member_id,from_day,until_day,captured_at,personal,team,submissions,tried,solved,active_days,records)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """;
        insert += complete ? """
                ON DUPLICATE KEY UPDATE from_day=VALUES(from_day),until_day=VALUES(until_day),
                captured_at=VALUES(captured_at),personal=VALUES(personal),team=VALUES(team),submissions=VALUES(submissions),
                tried=VALUES(tried),solved=VALUES(solved),active_days=VALUES(active_days),records=VALUES(records)
                """ : " ON DUPLICATE KEY UPDATE member_id=member_id";
        db.update(insert, task.key(), m.get("id").asText(), task.period().from(), task.period().through(), LocalDateTime.now(ZONE),
                m.hasNonNull("personal") ? m.get("personal").asInt() : null, m.hasNonNull("team") ? m.get("team").asInt() : null,
                records.size(), questions.size(), questions.size(), days.size(), records.toString());
        return complete;
    }
}
