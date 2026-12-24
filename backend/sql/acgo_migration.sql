USE cppkid_oj;

CREATE TABLE IF NOT EXISTS acgo_tracking (
    class_id BIGINT PRIMARY KEY,
    suffix CHAR(4) NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 0,
    enabled_from DATE DEFAULT NULL,
    last_error VARCHAR(255) DEFAULT NULL,
    FOREIGN KEY (class_id) REFERENCES class_group(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_snapshot (
    class_id BIGINT NOT NULL,
    suffix CHAR(4) NOT NULL,
    snapshot_day DATE NOT NULL,
    group_name VARCHAR(255) NOT NULL,
    members JSON NOT NULL,
    captured_at DATETIME NOT NULL,
    PRIMARY KEY (class_id, suffix, snapshot_day),
    FOREIGN KEY (class_id) REFERENCES class_group(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Upgrade existing installations. Do not backfill days before tracking was enabled.
SET @acgo_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='acgo_tracking' AND column_name='enabled_from'
), 'SELECT 1', 'ALTER TABLE acgo_tracking ADD COLUMN enabled_from DATE NULL');
PREPARE acgo_upgrade FROM @acgo_ddl;
EXECUTE acgo_upgrade;
DEALLOCATE PREPARE acgo_upgrade;
UPDATE acgo_tracking SET enabled_from=DATE(UTC_TIMESTAMP() + INTERVAL 8 HOUR)
WHERE enabled=1 AND enabled_from IS NULL;

CREATE TABLE IF NOT EXISTS acgo_run (
    class_id BIGINT NOT NULL,
    suffix CHAR(4) NOT NULL,
    snapshot_day DATE NOT NULL,
    state VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_at DATETIME DEFAULT NULL,
    finished_at DATETIME DEFAULT NULL,
    message VARCHAR(255) DEFAULT NULL,
    complete_count INT DEFAULT NULL,
    member_count INT DEFAULT NULL,
    PRIMARY KEY (class_id, suffix, snapshot_day),
    KEY idx_acgo_due (state, next_at),
    FOREIGN KEY (class_id) REFERENCES class_group(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_history_job (
    scope_key VARCHAR(64) PRIMARY KEY,
    target VARCHAR(24) NOT NULL,
    from_day DATE NOT NULL,
    until_day DATE NOT NULL,
    state VARCHAR(16) NOT NULL,
    started_at DATETIME NOT NULL,
    finished_at DATETIME DEFAULT NULL,
    total INT DEFAULT NULL,
    processed INT NOT NULL DEFAULT 0,
    incomplete INT NOT NULL DEFAULT 0,
    message VARCHAR(255) DEFAULT NULL,
    roster JSON DEFAULT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_history_member (
    scope_key VARCHAR(64) NOT NULL,
    member_id VARCHAR(24) NOT NULL,
    from_day DATE NOT NULL,
    until_day DATE NOT NULL,
    captured_at DATETIME NOT NULL,
    personal INT DEFAULT NULL,
    team INT DEFAULT NULL,
    submissions INT NOT NULL,
    tried INT NOT NULL,
    solved INT NOT NULL,
    active_days INT NOT NULL,
    records JSON NOT NULL,
    PRIMARY KEY (scope_key, member_id),
    FOREIGN KEY (scope_key) REFERENCES acgo_history_job(scope_key) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Accepted submissions only. Keep legacy yearly snapshots intact.
CREATE TABLE IF NOT EXISTS acgo_pass_member (
    scope_key VARCHAR(64) NOT NULL,
    member_id VARCHAR(24) NOT NULL,
    from_day DATE NOT NULL,
    until_day DATE NOT NULL,
    captured_at DATETIME NOT NULL,
    personal INT DEFAULT NULL,
    team INT DEFAULT NULL,
    submissions INT NOT NULL,
    tried INT NOT NULL,
    solved INT NOT NULL,
    active_days INT NOT NULL,
    records JSON NOT NULL,
    PRIMARY KEY (scope_key, member_id),
    FOREIGN KEY (scope_key) REFERENCES acgo_history_job(scope_key) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Multi-team binding. Preserve old numeric suffixes as archived data.
ALTER TABLE acgo_tracking MODIFY suffix VARCHAR(24) NOT NULL;
ALTER TABLE acgo_run MODIFY suffix VARCHAR(24) NOT NULL;
ALTER TABLE acgo_snapshot MODIFY suffix VARCHAR(24) NOT NULL;
UPDATE acgo_tracking SET enabled=0 WHERE suffix REGEXP '^[0-9]{4}$';
CREATE TABLE IF NOT EXISTS acgo_team (
    team_id VARCHAR(24) PRIMARY KEY,
    team_name VARCHAR(255) NOT NULL,
    member_count INT NOT NULL,
    group_list JSON NOT NULL,
    verified_at DATETIME NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_teacher_team (
    teacher_id BIGINT NOT NULL,
    team_id VARCHAR(24) NOT NULL,
    state VARCHAR(16) NOT NULL,
    requested_at DATETIME NOT NULL,
    reviewed_by BIGINT NULL,
    reviewed_at DATETIME NULL,
    PRIMARY KEY (teacher_id,team_id),
    KEY idx_team_access (team_id,state),
    FOREIGN KEY (teacher_id) REFERENCES `user`(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- A new binding gets a new immutable namespace even if a class is later transferred.
CREATE TABLE IF NOT EXISTS acgo_class_binding (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    class_id BIGINT NOT NULL UNIQUE,
    teacher_id BIGINT NOT NULL,
    team_id VARCHAR(24) NOT NULL,
    group_id VARCHAR(24) NOT NULL,
    FOREIGN KEY (class_id) REFERENCES class_group(id) ON DELETE CASCADE,
    FOREIGN KEY (teacher_id,team_id) REFERENCES acgo_teacher_team(teacher_id,team_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_question (
    question_id VARCHAR(24) PRIMARY KEY,
    tags JSON NOT NULL,
    updated_at DATETIME NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_week_start (
    class_id BIGINT PRIMARY KEY,
    start_day TINYINT NOT NULL CHECK (start_day BETWEEN 1 AND 7),
    FOREIGN KEY (class_id) REFERENCES class_group(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_paper_snapshot (
    binding_id BIGINT PRIMARY KEY,
    payload JSON NULL,
    captured_at DATETIME NULL,
    last_error VARCHAR(300) NULL,
    FOREIGN KEY (binding_id) REFERENCES acgo_class_binding(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS acgo_paper_schedule (
    binding_id BIGINT PRIMARY KEY,
    enabled TINYINT NOT NULL,
    FOREIGN KEY (binding_id) REFERENCES acgo_class_binding(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
