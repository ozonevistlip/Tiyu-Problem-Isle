USE cppkid_oj;

-- Closed days only. Personal and exam data are reusable by member; homework never crosses teams.
CREATE TABLE IF NOT EXISTS acgo_sync_record (
    source VARCHAR(32) NOT NULL,
    member_id VARCHAR(24) NOT NULL,
    record_id VARCHAR(100) COLLATE utf8mb4_bin NOT NULL,
    record_day DATE NOT NULL,
    payload JSON NOT NULL,
    PRIMARY KEY(source,member_id,record_id),
    KEY idx_sync_day(source,member_id,record_day)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_sync_progress (
    source VARCHAR(32) NOT NULL,
    member_id VARCHAR(24) NOT NULL,
    through_day DATE NOT NULL,
    PRIMARY KEY(source,member_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_sync_roster (
    binding_id BIGINT PRIMARY KEY,
    checked_on DATE NOT NULL,
    group_name VARCHAR(255) NOT NULL,
    members JSON NOT NULL,
    FOREIGN KEY (binding_id) REFERENCES acgo_class_binding(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_homework_cache (
    team_id VARCHAR(24) PRIMARY KEY,
    payload JSON NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_sync_repair (
    binding_id BIGINT NOT NULL,
    target_day DATE NOT NULL,
    member_id VARCHAR(24) NULL,
    failures JSON NULL,
    PRIMARY KEY(binding_id,target_day),
    FOREIGN KEY (binding_id) REFERENCES acgo_class_binding(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_sync_control (
    id TINYINT PRIMARY KEY,
    paused TINYINT NOT NULL DEFAULT 0,
    interval_ms INT NOT NULL DEFAULT 2500,
    member_ms INT NOT NULL DEFAULT 4000,
    rest_seconds INT NOT NULL DEFAULT 45,
    resume_at DATETIME NULL,
    reason VARCHAR(255) NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO acgo_sync_control(id) VALUES(1);

CREATE TABLE IF NOT EXISTS acgo_sync_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    scope_key VARCHAR(64) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    target_day DATE NOT NULL,
    started_at DATETIME NOT NULL,
    finished_at DATETIME NULL,
    state VARCHAR(16) NOT NULL,
    requests INT NOT NULL DEFAULT 0,
    pages INT NOT NULL DEFAULT 0,
    hits INT NOT NULL DEFAULT 0,
    members INT NOT NULL DEFAULT 0,
    additions INT NOT NULL DEFAULT 0,
    message VARCHAR(255) NULL,
    KEY idx_sync_task(scope_key,kind,target_day,started_at),
    KEY idx_sync_time(started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Import the old snapshots once. Keep original rows and all existing report tables.
CREATE TEMPORARY TABLE acgo_import AS
SELECT m.member_id, m.scope_key, b.team_id, m.records, m.personal, m.team,
       LEAST(m.until_day, DATE(m.captured_at)-INTERVAL 1 DAY) AS through_day
FROM acgo_pass_member m
LEFT JOIN acgo_class_binding b ON m.scope_key=CONCAT(b.class_id,'-b',b.id)
WHERE m.from_day='1970-01-01' AND (b.id IS NOT NULL OR m.scope_key LIKE 'team:%');
UPDATE acgo_import SET team_id=SUBSTRING(scope_key,6) WHERE scope_key LIKE 'team:%';

INSERT IGNORE INTO acgo_sync_record(source,member_id,record_id,record_day,payload)
SELECT IF(k.kind=1,'personal',CONCAT('team:',m.team_id)),m.member_id,r.rid,r.d,
       IF(k.kind=1,JSON_REMOVE(r.payload,'$.homeworkTitle','$.homeworkId','$.teamId','$.rankId'),r.payload)
FROM acgo_import m
JOIN JSON_TABLE(m.records,'$[*]' COLUMNS(
    rid VARCHAR(100) PATH '$.id', d DATE PATH '$.day', origin VARCHAR(32) PATH '$.source',
    payload JSON PATH '$')) r
JOIN (SELECT 1 AS kind UNION ALL SELECT 2) k
ON (k.kind=1 AND r.origin LIKE '%个人%') OR (k.kind=2 AND r.origin LIKE '%作业%')
WHERE r.rid IS NOT NULL AND r.d IS NOT NULL;

INSERT IGNORE INTO acgo_sync_progress
SELECT 'personal',member_id,MAX(through_day) FROM acgo_import WHERE personal IS NOT NULL GROUP BY member_id;
INSERT IGNORE INTO acgo_sync_progress
SELECT CONCAT('team:',team_id),member_id,MAX(through_day) FROM acgo_import WHERE team IS NOT NULL GROUP BY team_id,member_id;
DROP TEMPORARY TABLE acgo_import;

INSERT IGNORE INTO acgo_sync_record(source,member_id,record_id,record_day,payload)
SELECT p.event_name,p.uid,p.rid,DATE(LEFT(p.submitted,10)),p.payload
FROM acgo_paper_snapshot s
JOIN JSON_TABLE(s.payload,'$.papers[*]' COLUMNS(
    event_name VARCHAR(32) PATH '$.matchSourceName', uid VARCHAR(24) PATH '$.userId',
    rid VARCHAR(100) PATH '$.attendNo', submitted VARCHAR(64) PATH '$.submitTime', payload JSON PATH '$')) p
WHERE p.event_name IN ('GESP','CSP-J/S') AND p.uid IS NOT NULL AND p.rid IS NOT NULL AND DATE(LEFT(p.submitted,10)) IS NOT NULL;

-- A successful legacy lookup covered both events. Unknown members still get a baseline.
INSERT IGNORE INTO acgo_sync_progress
SELECT e.kind,p.uid,MAX(DATE(s.captured_at)-INTERVAL 1 DAY)
FROM acgo_paper_snapshot s
JOIN JSON_TABLE(s.payload,'$.papers[*]' COLUMNS(uid VARCHAR(24) PATH '$.userId')) p
CROSS JOIN (SELECT 'GESP' kind UNION ALL SELECT 'CSP-J/S') e
WHERE p.uid IS NOT NULL AND s.captured_at IS NOT NULL AND s.payload->'$.roster' IS NULL
GROUP BY e.kind,p.uid;
