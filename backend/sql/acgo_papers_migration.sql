USE cppkid_oj;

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
