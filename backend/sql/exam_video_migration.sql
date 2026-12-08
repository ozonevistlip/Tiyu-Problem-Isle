USE cppkid_oj;

CREATE TABLE IF NOT EXISTS exam_video_type (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(100) NOT NULL UNIQUE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS exam_video (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    type_id BIGINT NOT NULL,
    exam_year INT NOT NULL,
    title VARCHAR(150) NOT NULL,
    file_path VARCHAR(255) NOT NULL,
    mime_type VARCHAR(100) NOT NULL,
    KEY idx_exam_video_type_year (type_id, exam_year),
    FOREIGN KEY (type_id) REFERENCES exam_video_type(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
