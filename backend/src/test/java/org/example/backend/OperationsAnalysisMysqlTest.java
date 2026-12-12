package org.example.backend;

import org.example.backend.service.OperationsAnalysisService;
import org.example.backend.service.OperationsWeeklyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks profiling and cleaned aggregates using synthetic MySQL rows. */
@EnabledIfEnvironmentVariable(named = "OPERATIONS_TEST_MYSQL_URL", matches = "jdbc:mysql:.*")
class OperationsAnalysisMysqlTest {
    @Test void excludedRecordsDoNotReachAggregatesAndOnlyFieldMetadataLeavesTheHospital() {
        var connection = new SingleConnectionDataSource(System.getenv("OPERATIONS_TEST_MYSQL_URL"),
                System.getenv("OPERATIONS_TEST_MYSQL_USER"), System.getenv("OPERATIONS_TEST_MYSQL_PASSWORD"), true);
        try {
            var jdbc = new JdbcTemplate(connection);
            jdbc.execute("CREATE TEMPORARY TABLE departments (dept_id INT, dept_name VARCHAR(50))");
            jdbc.execute("""
                    CREATE TEMPORARY TABLE schedules (schedule_id INT, work_date DATE, dept_id INT, doctor_id BIGINT,
                    time_slot INT, room_id INT, max_slots INT, available_slots INT, status VARCHAR(20))
                    """);
            jdbc.execute("""
                    CREATE TEMPORARY TABLE appointments (appointment_id BIGINT, schedule_id INT, patient_id BIGINT,
                    appointment_status VARCHAR(30))
                    """);
            var day = OperationsWeeklyService.lastWeekStart();
            jdbc.update("INSERT INTO departments VALUES (1,'内科')");
            jdbc.update("""
                    INSERT INTO schedules VALUES (1,?,1,6,0,1,10,4,'open'), (2,?,1,6,0,1,10,4,'open'),
                        (3,?,1,6,1,1,10,11,'open'), (4,?,1,6,2,1,10,4,NULL),
                        (5,?,1,6,0,1,10,8,'open')
                    """, day, day, day, day, day.minusDays(1));
            jdbc.update("""
                    INSERT INTO appointments VALUES (11,1,90001,'booked'), (12,1,90001,'pending'),
                        (13,1,90002,'cancelled'), (14,1,90003,NULL), (15,3,90004,'booked')
                    """);
            var data = new OperationsAnalysisService(jdbc).read(day, day);
            for (var profile : data.quality()) {
                assertEquals(5, profile.rows());
                assertEquals(2, profile.accepted());
                assertEquals(1, profile.missingRows());
                assertEquals(1, profile.duplicates());
                assertEquals(1, profile.anomalies());
                assertTrue(profile.fields().stream().anyMatch(field -> field.name().contains("status")
                        && field.missing() == 1 && field.sqlType().equals("VARCHAR")));
            }
            assertEquals(2, data.daily().size());
            var current = data.daily().stream().filter(row -> row.day().equals(day)).findFirst().orElseThrow();
            assertEquals(2, current.appointments());
            assertEquals(1, current.cancellations());
            assertEquals(10, current.capacity());
            assertEquals(6, current.occupied());
        } finally {
            connection.destroy();
        }
    }
}
