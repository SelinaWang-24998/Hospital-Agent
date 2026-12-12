CREATE TABLE IF NOT EXISTS operations_daily_run (
    work_date DATE PRIMARY KEY,
    refreshed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS operations_daily_department (
    work_date DATE NOT NULL,
    dept_id INT NOT NULL,
    dept_name VARCHAR(100) NOT NULL,
    appointments BIGINT NOT NULL,
    cancellations BIGINT NOT NULL,
    total_slots BIGINT NOT NULL,
    occupied_slots BIGINT NOT NULL,
    PRIMARY KEY (work_date, dept_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
