package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.sql.Statement;
import java.time.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AcgoSyncService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> EVENTS = Set.of("GESP", "CSP-J/S");
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public record Settings(boolean paused, int intervalMs, int memberMs, int restSeconds,
                           LocalDateTime resumeAt, String reason) {
        public boolean blocked() {
            return paused || resumeAt != null && resumeAt.isAfter(LocalDateTime.now(ZONE));
        }
    }

    public Settings settings() {
        return db.queryForObject("SELECT * FROM acgo_sync_control WHERE id=1", (rs,i) ->
                new Settings(rs.getBoolean("paused"),rs.getInt("interval_ms"),rs.getInt("member_ms"),
                        rs.getInt("rest_seconds"),rs.getObject("resume_at", LocalDateTime.class),rs.getString("reason")));
    }

    @Transactional
    public void configure(boolean paused, int interval, int member, int rest) {
        if (interval < 2000 || interval > 10000 || member < 3000 || member > 30000 || rest < 30 || rest > 300)
            throw new BusinessException(ErrorCode.PARAM_ERROR, "采集间隔超出允许范围");
        db.update("""
                UPDATE acgo_sync_control SET paused=?,interval_ms=?,member_ms=?,rest_seconds=?,
                reason=IF(resume_at>?,reason,NULL) WHERE id=1
                """, paused, interval, member, rest, LocalDateTime.now(ZONE));
        if (!paused) db.update("UPDATE acgo_run SET state='QUEUED',next_at=?,attempts=0 WHERE state='LOGIN'",
                LocalDateTime.now(ZONE));
    }

    void checkFailure(JsonNode result) {
        String code = result.path("code").asText();
        if ("LOGIN".equals(code)) {
            db.update("UPDATE acgo_sync_control SET paused=1,reason='登录失效，请重新登录后恢复采集' WHERE id=1");
        } else if ("RATE".equals(code)) {
            long seconds = Math.max(3600, result.path("retrySeconds").asLong());
            db.update("UPDATE acgo_sync_control SET resume_at=?,reason='ACGO 限流，已暂停请求' WHERE id=1",
                    LocalDateTime.now(ZONE).plusSeconds(seconds));
        }
    }

    long begin(String scope, String kind, LocalDate day) {
        var keys = new GeneratedKeyHolder();
        db.update(c -> {
            var stmt = c.prepareStatement("""
                    INSERT INTO acgo_sync_log(scope_key,kind,target_day,started_at,state) VALUES (?,?,?,?,'RUNNING')
                    """, Statement.RETURN_GENERATED_KEYS);
            stmt.setString(1,scope);
            stmt.setString(2,kind);
            stmt.setObject(3,day);
            stmt.setObject(4,LocalDateTime.now(ZONE));
            return stmt;
        },keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    void finish(long id, String state, String message, JsonNode stats, int additions) {
        db.update("""
                UPDATE acgo_sync_log SET finished_at=?,state=?,message=LEFT(?,255),requests=?,pages=?,hits=?,members=?,additions=?
                WHERE id=?
                """, LocalDateTime.now(ZONE),state,message,stats.path("requests").asInt(),stats.path("pages").asInt(),stats.path("hits").asInt(),
                stats.path("members").asInt(),additions,id);
    }

    public Map<String,Object> monitor() {
        return Map.of("settings",settings(),"roster",db.queryForMap("""
                SELECT COUNT(*) memberships, COUNT(DISTINCT m.uid) students
                FROM acgo_sync_roster r
                JOIN JSON_TABLE(r.members, '$[*]' COLUMNS(uid VARCHAR(24) PATH '$.id')) m
                WHERE r.checked_on=?
                """,LocalDate.now(ZONE)),"jobs",db.queryForList("""
                SELECT l.id,l.scope_key scopeKey,l.kind,l.target_day targetDay,l.started_at startedAt,
                l.finished_at finishedAt,l.state,l.requests,l.pages,l.hits,l.members,l.additions,l.message,c.class_name className
                FROM acgo_sync_log l LEFT JOIN acgo_class_binding b ON l.scope_key=CONCAT('b',b.id)
                LEFT JOIN class_group c ON c.id=b.class_id ORDER BY l.id DESC LIMIT 100
                """),"totals",db.queryForMap("""
                SELECT COUNT(*) jobs,COALESCE(SUM(requests),0) requests,COALESCE(SUM(pages),0) pages,COALESCE(SUM(hits),0) hits,
                COALESCE(SUM(additions),0) additions,COALESCE(SUM(state IN ('FAILED','PARTIAL')),0) failures
                FROM acgo_sync_log WHERE started_at>=?
                """,LocalDate.now(ZONE).atStartOfDay()),"classes",db.queryForList("""
                SELECT c.class_name className, b.team_id teamId, b.group_id groupId,
                  t.enabled practice,COALESCE(p.enabled,t.enabled,0) papers,
                  (SELECT MAX(s.captured_at) FROM acgo_snapshot s WHERE s.class_id=c.id
                     AND s.suffix=CONCAT('b',b.id)) practiceAt,
                  ps.captured_at papersAt,ps.last_error paperError,
                  JSON_LENGTH(r.members) memberCount
                FROM class_group c JOIN acgo_class_binding b ON c.id=b.class_id AND c.teacher_id=b.teacher_id
                JOIN acgo_teacher_team a ON a.team_id=b.team_id AND a.teacher_id=b.teacher_id AND a.state='APPROVED'
                LEFT JOIN acgo_tracking t ON t.class_id=c.id AND t.suffix=CONCAT('b',b.id)
                LEFT JOIN acgo_paper_schedule p ON p.binding_id=b.id
                LEFT JOIN acgo_paper_snapshot ps ON ps.binding_id=b.id
                LEFT JOIN acgo_sync_roster r ON r.binding_id=b.id
                ORDER BY c.id DESC
                """),"queue",db.queryForList("""
                SELECT c.class_name className, r.snapshot_day targetDay, r.state, r.next_at nextAt
                FROM acgo_run r JOIN class_group c ON c.id=r.class_id
                WHERE r.state IN ('QUEUED','RUNNING','RETRY') ORDER BY r.next_at LIMIT 100
                """));
    }

    private JsonNode parse(String raw) {
        try { return json.readTree(raw); }
        catch (IOException e) { throw new IllegalStateException("ACGO 本地记录格式错误",e); }
    }

    // Only send day cursors to Chrome. Never send another group's historical records or remarks.
    ObjectNode plan(String team, LocalDate day, boolean papers, boolean repair, List<Long> bindings) {
        LocalDate today = LocalDate.now(ZONE);
        var plan = json.createObjectNode().put("today",today.toString()).put("day",day.toString()).put("repair",repair);
        plan.set("settings",json.valueToTree(settings()));
        var progress = plan.putObject("progress");
        db.query("SELECT member_id,source,through_day FROM acgo_sync_progress WHERE source IN (?,?)", rs -> {
            String source = rs.getString(2);
            progress.withObjectProperty(rs.getString(1)).put(source.startsWith("team:") ? "team" : source,rs.getString(3));
        }, papers ? "GESP" : "personal", papers ? "CSP-J/S" : "team:" + team);
        var rosters = plan.putObject("rosters");
        if (!repair) for (long binding : bindings) {
            db.query("""
                    SELECT b.group_id,r.group_name,r.members FROM acgo_sync_roster r
                    JOIN acgo_class_binding b ON b.id=r.binding_id
                    WHERE b.id=? AND b.team_id=? AND r.checked_on=?
                    """, rs -> {
                String group = rs.getString(1);
                rosters.putObject(group).put("groupId",group).put("name",rs.getString(2)).set("members",parse(rs.getString(3)));
            },binding,team,today);
        }
        if (repair && !papers && !bindings.isEmpty()) {
            db.query("SELECT failures FROM acgo_sync_repair WHERE binding_id=? AND target_day=? AND failures IS NOT NULL",
                    rs -> { plan.set("retry",parse(rs.getString(1))); },bindings.get(0),day);
        }
        if (!papers) {
            var tags = plan.putObject("tags");
            db.query("SELECT question_id,tags FROM acgo_question", rs -> {
                tags.set(rs.getString(1),parse(rs.getString(2)));
            });
            db.query("SELECT payload FROM acgo_homework_cache WHERE team_id=?", rs -> {
                plan.set("homework",parse(rs.getString(1)));
            },team);
        }
        return plan;
    }

    void homework(String team, JsonNode memo) {
        if (memo.isObject()) db.update("""
                INSERT INTO acgo_homework_cache(team_id,payload) VALUES(?,?)
                ON DUPLICATE KEY UPDATE payload=VALUES(payload)
                """,team,memo.toString());
    }

    void roster(long binding, String name, JsonNode members, LocalDate checked) {
        var clean = json.createArrayNode();
        Set<String> ids = new HashSet<>();
        for (JsonNode m : members) {
            String id = m.path("id").asText();
            if (!id.matches("[1-9][0-9]{0,23}") || !ids.add(id)) throw new IllegalArgumentException("invalid roster");
            clean.addObject().put("id",id).put("nickname",m.path("nickname").asText()).put("remark",m.path("remark").asText());
        }
        db.update("""
                INSERT INTO acgo_sync_roster(binding_id,checked_on,group_name,members) VALUES(?,?,?,?)
                ON DUPLICATE KEY UPDATE checked_on=VALUES(checked_on),group_name=VALUES(group_name),members=VALUES(members)
                """,binding,checked,name,clean.toString());
        // A manual roster refresh must immediately remove departed members from history and papers.
        db.update("""
                UPDATE acgo_history_job h JOIN acgo_class_binding b ON h.scope_key=CONCAT(b.class_id,'-b',b.id)
                SET h.roster=? WHERE b.id=?
                """,clean.toString(),binding);
    }

    JsonNode visibleMembers(long binding, JsonNode members, String field) {
        String raw = db.query("SELECT members FROM acgo_sync_roster WHERE binding_id=?",
                (rs,i)->rs.getString(1),binding).stream().findFirst().orElse(null);
        if (raw == null || !members.isArray()) return members;
        Set<String> ids = new HashSet<>();
        for (var m : parse(raw)) ids.add(m.path("id").asText());
        var visible = json.createArrayNode();
        for (var row : members) if (ids.contains(field.isEmpty() ? row.asText() : row.path(field).asText())) visible.add(row);
        return visible;
    }

    ObjectNode visiblePapers(long binding, ObjectNode snapshot) {
        snapshot.set("papers",visibleMembers(binding,snapshot.path("papers"),"userId"));
        snapshot.set("missing",visibleMembers(binding,snapshot.path("missing"),""));
        if (snapshot.has("roster")) {
            var roster = visibleMembers(binding,snapshot.get("roster"),"id");
            snapshot.set("roster",roster);
            snapshot.put("memberCount",roster.size());
        }
        return snapshot;
    }

    private void progress(String source, String id, LocalDate through) {
        db.update("""
                INSERT INTO acgo_sync_progress(source,member_id,through_day) VALUES(?,?,?)
                ON DUPLICATE KEY UPDATE through_day=GREATEST(through_day,VALUES(through_day))
                """,source,id,through);
    }

    private int write(String source, String id, LocalDate start, LocalDate end, List<JsonNode> items, boolean replace) {
        List<Object[]> args = new ArrayList<>();
        boolean paper = EVENTS.contains(source);
        Set<String> seen = new HashSet<>();
        for (JsonNode row : items) {
            String key = row.path(paper ? "attendNo" : "id").asText();
            LocalDate day = LocalDate.parse(paper ? row.path("submitTime").asText().substring(0,10).replace('/','-')
                    : row.path("day").asText());
            if (day.isBefore(start) || day.isAfter(end) || key.isBlank() || !seen.add(key)
                    || (!paper && (!row.path("passed").asBoolean() || !row.path("question").asText().matches("[0-9]+"))))
                throw new IllegalArgumentException("invalid ACGO delta");
            ObjectNode record = row.deepCopy();
            if ("personal".equals(source)) {
                record.remove(List.of("teamId","homeworkId","homeworkTitle","rankId"));
                record.put("source","个人");
            } else if (!paper) record.put("source","作业").put("teamId",source.substring(5));
            args.add(new Object[]{source,id,key,day,record.toString()});
        }
        if (replace) db.update("""
                DELETE FROM acgo_sync_record WHERE source=? AND member_id=? AND record_day BETWEEN ? AND ?
                """,source,id,start,end);
        if (!args.isEmpty()) db.batchUpdate("""
                INSERT INTO acgo_sync_record(source,member_id,record_id,record_day,payload) VALUES(?,?,?,?,?)
                ON DUPLICATE KEY UPDATE record_day=VALUES(record_day),payload=VALUES(payload)
                """,args);
        // A one-day repair must not claim a gap before that day was collected.
        if (!replace || start.equals(LocalDate.of(1970,1,1))) {
            progress(source,id,end.isBefore(LocalDate.now(ZONE)) ? end : LocalDate.now(ZONE).minusDays(1));
        }
        return args.size();
    }

    private List<JsonNode> subset(JsonNode member, boolean personal) {
        List<JsonNode> rows = new ArrayList<>();
        for (JsonNode row : member.path("records")) {
            if (row.path("source").asText().contains(personal ? "个人" : "作业")) rows.add(row);
        }
        return rows;
    }

    @Transactional
    public void seed(String team, JsonNode member, LocalDate through) {
        if (!member.path("fullScan").asBoolean()) return;
        String id = member.path("id").asText();
        LocalDate first = LocalDate.of(1970,1,1);
        if (member.hasNonNull("personal")) write("personal",id,first,through,subset(member,true),true);
        if (member.hasNonNull("team")) write("team:"+team,id,first,through,subset(member,false),true);
    }

    private ObjectNode summarize(String id, List<ObjectNode> records, JsonNode status) {
        var member = json.createObjectNode().put("id",id).put("version",2);
        int personal = 0, team = 0;
        Set<String> solved = new HashSet<>();
        for (ObjectNode r : records) {
            String source = r.path("source").asText();
            if (source.contains("个人")) personal++;
            if (source.contains("作业")) team++;
            solved.add(r.path("question").asText());
        }
        member.put("personal",personal).put("team",team).put("tried",solved.size()).put("solved",solved.size());
        if (!status.hasNonNull("personal")) member.putNull("personal");
        if (!status.hasNonNull("team")) member.putNull("team");
        member.set("records",json.valueToTree(records));
        return member;
    }

    public record PracticeBatch(ArrayNode archive, int additions) {}

    @Transactional
    public PracticeBatch practice(long binding, String team, LocalDate day, JsonNode group, ObjectNode plan) {
        var members = group.path("members");
        var delta = group.path("delta");
        if (!members.isArray() || !delta.isArray() || members.size()!=delta.size()) throw new IllegalArgumentException("missing delta");
        roster(binding,group.path("name").asText(),members,LocalDate.parse(plan.path("today").asText()));
        var archive = json.createArrayNode();
        int count = 0;
        String homework = "team:" + team;
        var failures = json.createObjectNode();
        for (int i=0; i<members.size(); i++) {
            ObjectNode member = (ObjectNode)members.get(i);
            String id = member.path("id").asText();
            var item = delta.get(i);
            if (!id.equals(item.path("id").asText()) || !item.path("records").isArray()) throw new IllegalArgumentException("member mismatch");
            for (String kind : List.of("personal","team")) {
                String from = kind + "From";
                if (!item.hasNonNull(kind)) failures.withObjectProperty(id).put(kind,true);
                if (item.hasNonNull(kind) && item.hasNonNull(from)) {
                    boolean personal = kind.equals("personal");
                    count += write(personal ? kind : homework,id,LocalDate.parse(item.get(from).asText()),day,
                            subset(item,personal),plan.path("repair").asBoolean());
                }
            }
            Set<String> fresh = new HashSet<>();
            for (JsonNode row : item.path("records")) fresh.add(row.path("id").asText());
            Map<String,ObjectNode> merged = new LinkedHashMap<>();
            db.query("""
                    SELECT source,record_id,payload FROM acgo_sync_record
                    WHERE member_id=? AND source IN ('personal',?) ORDER BY record_day DESC,source
                    """, rs -> {
                String key = rs.getString(2);
                ObjectNode r = (ObjectNode)parse(rs.getString(3));
                boolean personal = "personal".equals(rs.getString(1));
                if (personal) r.remove(List.of("teamId","homeworkId","homeworkTitle","rankId"));
                if (merged.containsKey(key)) {
                    if (!merged.get(key).path("question").equals(r.path("question"))) throw new IllegalArgumentException("submission conflict");
                    r.put("source","个人及作业");
                    if (r.path("tags").isEmpty()) r.set("tags",merged.get(key).path("tags"));
                } else r.put("source",personal ? "个人" : "作业");
                if (!fresh.contains(key)) r.put("cached",true);
                merged.put(key,r);
            },id,homework);
            var rows = new ArrayList<>(merged.values());
            rows.sort(Comparator.comparing((ObjectNode r) -> r.path("day").asText()+r.path("time").asText()).reversed());
            archive.add(summarize(id,rows,item));
            member.setAll(summarize(id,rows.stream().filter(r -> day.toString().equals(r.path("day").asText())).toList(),item));
        }
        if (plan.path("repair").asBoolean() && !failures.isEmpty()) {
            db.update("UPDATE acgo_sync_repair SET failures=? WHERE binding_id=? AND target_day=?",
                    failures.toString(),binding,day);
        }
        return new PracticeBatch(archive,count);
    }

    @Transactional
    public int papers(long binding, ObjectNode data, ObjectNode plan) {
        if (!data.path("roster").isArray() || !data.path("completed").isArray() ||
                data.path("roster").size()!=data.path("memberCount").asInt()) throw new IllegalArgumentException("missing paper roster");
        LocalDate day = LocalDate.parse(plan.path("day").asText());
        roster(binding,data.path("groupName").asText(),data.get("roster"),LocalDate.parse(plan.path("today").asText()));
        Set<String> ids = new HashSet<>();
        for (var m : data.get("roster")) ids.add(m.path("id").asText());
        String target = plan.path("member").asText("");
        if (!target.isEmpty() && !ids.contains(target)) throw new IllegalArgumentException("student outside paper roster");
        var groups = new HashMap<String,List<JsonNode>>();
        for (var r : data.path("papers")) {
            String id = r.path("userId").asText();
            if (!ids.contains(id)) throw new IllegalArgumentException("unexpected paper owner");
            groups.computeIfAbsent(id+":"+r.path("matchSourceName").asText(), k -> new ArrayList<>()).add(r);
        }
        int count = 0;
        for (var result : data.get("completed")) {
            String id = result.path("id").asText(), title = result.path("title").asText();
            if (!ids.contains(id) || (!target.isEmpty() && !target.equals(id)) || !EVENTS.contains(title))
                throw new IllegalArgumentException("unexpected event");
            count += write(title,id,LocalDate.parse(result.path("from").asText()),day,
                    groups.getOrDefault(id+":"+title,List.of()),plan.path("repair").asBoolean());
            groups.remove(id+":"+title);
        }
        if (!groups.isEmpty()) throw new IllegalArgumentException("incomplete paper event");
        var rows = data.putArray("papers");
        for (String id : ids) db.query("""
                SELECT payload FROM acgo_sync_record WHERE member_id=? AND source IN ('GESP','CSP-J/S')
                ORDER BY record_day DESC
                """, rs -> { rows.add(parse(rs.getString(1))); },id);
        data.remove(List.of("completed","stats"));
        return count;
    }
}
