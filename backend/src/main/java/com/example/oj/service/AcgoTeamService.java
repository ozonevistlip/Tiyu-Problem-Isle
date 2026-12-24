package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.common.ErrorCode;
import com.example.oj.utils.UserContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AcgoTeamService {
    static final String JOINS = """
            FROM acgo_tracking t JOIN class_group c ON c.id=t.class_id
            JOIN `user` u ON u.id=c.teacher_id
            JOIN acgo_class_binding b ON b.class_id=c.id AND b.teacher_id=c.teacher_id AND t.suffix=CONCAT('b',b.id)
            JOIN acgo_teacher_team a ON a.teacher_id=b.teacher_id AND a.team_id=b.team_id
            """;
    static final String ELIGIBLE = """
            WHERE a.state='APPROVED' AND t.enabled=1 AND c.status=1 AND u.status=1 AND u.role='teacher'
            """;
    static final String ACTIVE = JOINS + ELIGIBLE;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    @Value("${ACGO_WORKER_PORT:18766}") private int port;
    @Value("${ACGO_WORKER_TOKEN:}") private String token;
    @Value("${ACGO_COLLECTOR_ACCOUNT:}") private String account;

    public record Team(String teacherId, String teacher, String teamId, String state, String name,
                       Integer count, JsonNode groups, String verifiedAt) {}
    public record Directory(String account, List<Team> teams) {}
    public record Challenge(String teamId, String groupName) {}
    public record Binding(String teamId, String groupId, String recommendation) {}

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.PARAM_ERROR, message);
    }

    static String teamId(String link) {
        var match = java.util.regex.Pattern.compile(
                "^https://(?:www\\.)?acgo\\.cn/team/([1-9][0-9]{0,23})(?:/[a-zA-Z0-9_-]*)*/?(?:[?#].*)?$")
                .matcher(link == null ? "" : link.trim());
        if (!match.matches()) throw invalid("请粘贴 https://www.acgo.cn/team/ 开头的团队链接");
        return match.group(1);
    }

    private JsonNode parse(String raw) {
        try { return raw == null ? json.createArrayNode() : json.readTree(raw); }
        catch (Exception ex) { throw invalid("分组信息异常，请重新验证团队"); }
    }

    public Directory list(boolean admin) {
        if (admin) UserContext.requireSuperAdmin(); else UserContext.requireTeacher();
        String sql = """
                SELECT a.teacher_id,COALESCE(NULLIF(u.real_name,''),u.username),a.team_id,a.state,
                       t.team_name,t.member_count,t.group_list,t.verified_at
                FROM acgo_teacher_team a JOIN `user` u ON u.id=a.teacher_id
                LEFT JOIN acgo_team t ON t.team_id=a.team_id
                """ + (admin ? " WHERE a.state='APPROVED' " : " WHERE a.teacher_id=? ") + " ORDER BY a.requested_at DESC";
        return new Directory(account, db.query(sql, (r,i) -> {
            boolean show = admin || "APPROVED".equals(r.getString(4));
            return new Team(r.getString(1),r.getString(2),r.getString(3),show ? "APPROVED" : "UNBOUND",
                    show ? r.getString(5) : null, show ? r.getObject(6,Integer.class) : null,
                    parse(show ? r.getString(7) : null), show ? r.getString(8) : null);
        }, admin ? new Object[]{} : new Object[]{UserContext.userId()}));
    }

    // A link alone cannot prove control of a team visible to the shared collector.
    // Keep one expiring challenge per teacher/team, reusing the existing state field.
    public Challenge begin(String link) {
        UserContext.requireTeacher();
        String id = teamId(link);
        String code = "TY" + UUID.randomUUID().toString().substring(0,8).toUpperCase(Locale.ROOT);
        db.update("""
                INSERT INTO acgo_teacher_team(teacher_id,team_id,state,requested_at) VALUES (?,?,?,NOW())
                ON DUPLICATE KEY UPDATE requested_at=IF(state='APPROVED',requested_at,NOW()),
                    state=IF(state='APPROVED',state,VALUES(state))
                """, UserContext.userId(), id, code);
        return new Challenge(id, challenge(id));
    }

    private String challenge(String id) {
        return db.query("""
                SELECT state FROM acgo_teacher_team WHERE teacher_id=? AND team_id=?
                AND state REGEXP '^TY[0-9A-F]{8}$' AND requested_at>NOW()-INTERVAL 30 MINUTE
                """,(r,i)->r.getString(1),UserContext.userId(),id).stream().findFirst()
                .orElseThrow(()->invalid("团队已绑定或验证已过期，请刷新列表或重新获取分组名"));
    }

    @Transactional
    public void connect(String id) {
        UserContext.requireTeacher();
        String code = challenge(id);
        JsonNode info = inspect(id);
        boolean found = false;
        for (JsonNode g : info.get("groups")) {
            if (code.equals(g.path("name").asText()) && g.path("count").asInt(-1)==0) found = true;
        }
        if (!found) throw invalid("尚未找到指定的空分组，请核对分组名和团队链接后重试");
        int n = db.update("""
                UPDATE acgo_teacher_team SET state='APPROVED',reviewed_by=NULL,reviewed_at=NOW()
                WHERE teacher_id=? AND team_id=? AND state=? AND requested_at>NOW()-INTERVAL 30 MINUTE
                """, UserContext.userId(),id,code);
        if (n!=1) throw invalid("验证已过期，请重新获取分组名");
        store(id,info);
    }

    public void verify(String id, boolean admin) {
        if (admin) UserContext.requireSuperAdmin(); else UserContext.requireTeacher();
        if (!id.matches("[1-9][0-9]{0,23}") || db.queryForObject(
                "SELECT COUNT(*) FROM acgo_teacher_team WHERE team_id=? AND (? OR (teacher_id=? AND state='APPROVED'))",
                Integer.class, id, admin, UserContext.userId()) == 0) throw invalid("团队尚未授权");
        store(id,inspect(id));
    }

    private JsonNode inspect(String id) {
        if (!id.matches("[1-9][0-9]{0,23}")) throw invalid("团队编号无效");
        JsonNode info;
        try {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/inspect/" + id))
                    .timeout(Duration.ofSeconds(55)).header("Authorization", "Bearer " + token)
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            var result = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (result.statusCode() == 409) throw invalid("采集服务忙，请稍后再验证");
            info = json.readTree(result.body());
        } catch (BusinessException ex) { throw ex; }
        catch (Exception ex) { throw invalid("无法连接采集服务，请检查登录状态和配置"); }
        if (!id.equals(info.path("teamId").asText()) || !info.path("groups").isArray()) {
            throw invalid("无法读取团队，请确认采集账号已登录、已加入且有成员查看权限");
        }
        return info;
    }

    private void store(String id, JsonNode info) {
        var groups = json.createArrayNode();
        for (JsonNode group : info.get("groups")) {
            if (!group.path("name").asText().matches("TY[0-9A-F]{8}")) groups.add(group);
        }
        db.update("""
                INSERT INTO acgo_team(team_id,team_name,member_count,group_list,verified_at) VALUES (?,?,?,?,NOW())
                ON DUPLICATE KEY UPDATE team_name=VALUES(team_name),member_count=VALUES(member_count),
                    group_list=VALUES(group_list),verified_at=NOW()
                """,id,info.path("name").asText(),info.path("count").asInt(),groups.toString());
    }

    @Transactional
    public void disconnect(long teacher, String team, boolean admin) {
        if (admin) UserContext.requireSuperAdmin();
        else {
            UserContext.requireTeacher();
            teacher = UserContext.userId();
        }
        int n = db.update("""
                UPDATE acgo_teacher_team SET state='REVOKED',reviewed_by=?,reviewed_at=NOW()
                WHERE teacher_id=? AND team_id=? AND state='APPROVED'
                """, UserContext.userId(),teacher,team);
        if (n!=1) throw invalid("团队未绑定，请刷新列表");
        db.update("""
                UPDATE acgo_tracking t JOIN acgo_class_binding b ON b.class_id=t.class_id
                SET t.enabled=0 WHERE b.teacher_id=? AND b.team_id=?
                """,teacher,team);
        db.update("DELETE FROM acgo_class_binding WHERE teacher_id=? AND team_id=?",teacher,team);
    }

    private String ownClass(long id) {
        UserContext.requireTeacher();
        return db.query("SELECT class_name FROM class_group WHERE id=? AND teacher_id=? AND status=1",
                (r,i)->r.getString(1),id,UserContext.userId()).stream().findFirst().orElseThrow(()->invalid("班级不可用"));
    }

    public int weekday(long id) {
        if (!"SUPER_ADMIN".equals(UserContext.role())) ownClass(id);
        return db.query("SELECT start_day FROM acgo_week_start WHERE class_id=?",
                (r,i) -> r.getInt(1), id).stream().findFirst().orElse(1);
    }

    public void setWeekday(long id, int weekday) {
        ownClass(id);
        if (weekday < 1 || weekday > 7) throw invalid("请选择周一至周日");
        db.update("""
                INSERT INTO acgo_week_start(class_id,start_day) VALUES (?,?)
                ON DUPLICATE KEY UPDATE start_day=VALUES(start_day)
                """, id, weekday);
    }

    public Binding binding(long id) {
        String name = ownClass(id).trim();
        String hint = name.matches(".*[0-9]{4}") ? name.substring(name.length()-4) : "";
        return db.query("""
                SELECT b.team_id,b.group_id FROM acgo_class_binding b JOIN acgo_teacher_team a
                ON a.teacher_id=b.teacher_id AND a.team_id=b.team_id
                WHERE b.class_id=? AND b.teacher_id=? AND a.state='APPROVED'
                """,(r,i)->new Binding(r.getString(1),r.getString(2),hint),id,UserContext.userId())
                .stream().findFirst().orElse(new Binding(null,null,hint));
    }

    @Transactional
    public void bind(long id, String team, String group) {
        ownClass(id);
        long teacher = UserContext.userId();
        String raw = db.query("""
                SELECT t.group_list FROM acgo_team t JOIN acgo_teacher_team a ON a.team_id=t.team_id
                WHERE a.teacher_id=? AND a.team_id=? AND a.state='APPROVED' FOR UPDATE
                """,(r,i)->r.getString(1),teacher,team).stream().findFirst().orElseThrow(()->invalid("团队尚未授权"));
        boolean found = false;
        for (JsonNode item : parse(raw)) if (item.path("id").asText().equals(group)) found = true;
        if (!found) throw invalid("请刷新团队并选择有效分组");
        var existing = binding(id);
        if (team.equals(existing.teamId()) && group.equals(existing.groupId())) return;
        db.update("DELETE FROM acgo_class_binding WHERE class_id=?",id);
        db.update("INSERT INTO acgo_class_binding(class_id,teacher_id,team_id,group_id) VALUES (?,?,?,?)",
                id,teacher,team,group);
        db.update("UPDATE acgo_tracking SET enabled=0 WHERE class_id=?",id);
    }
}
