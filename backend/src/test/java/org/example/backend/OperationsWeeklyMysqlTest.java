package org.example.backend;

import org.example.backend.service.OperationsWeeklyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the actual MySQL report SQL against a disposable synthetic schema. */
@EnabledIfEnvironmentVariable(named = "OPERATIONS_TEST_MYSQL_URL", matches = "jdbc:mysql:.*")
class OperationsWeeklyMysqlTest {
    @Test void backfillIsIdempotentAndRatesAreWeightedWithNoJoinFanOut() {
        var source = new SingleConnectionDataSource(System.getenv("OPERATIONS_TEST_MYSQL_URL"),
                System.getenv("OPERATIONS_TEST_MYSQL_USER"), System.getenv("OPERATIONS_TEST_MYSQL_PASSWORD"), true);
        try {
            var jdbc = new JdbcTemplate(source);
            String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
            assertTrue(schema != null && schema.startsWith("operations_weekly_test"), "Use an empty operations_weekly_test schema");
            jdbc.execute("CREATE TABLE departments (dept_id INT PRIMARY KEY, dept_name VARCHAR(50))");
            jdbc.execute("CREATE TABLE schedules (schedule_id INT PRIMARY KEY, dept_id INT, work_date DATE, "
                    + "max_slots INT, available_slots INT, status VARCHAR(20))");
            jdbc.execute("CREATE TABLE appointments (appointment_id INT PRIMARY KEY, schedule_id INT, appointment_status VARCHAR(30))");
            new ResourceDatabasePopulator(new ClassPathResource("db/operations-daily.sql")).execute(source);
            runScenario(jdbc, new TransactionTemplate(new DataSourceTransactionManager(source)));
        } finally {
            source.destroy();
        }
    }

    private void runScenario(JdbcTemplate jdbc, TransactionTemplate tx) {
        var service = new OperationsWeeklyService(jdbc);
        var week = OperationsWeeklyService.lastWeekStart();
        var previous = week.minusWeeks(1);
        var end = week.plusDays(6);
        jdbc.update("INSERT INTO departments VALUES (1,'内科'), (2,'外科'), (3,'眼科')");
        jdbc.update("""
                INSERT INTO schedules VALUES
                (1,1,?,10,0,'full'), (2,1,?,30,20,'open'), (3,1,?,20,15,'open'),
                (4,2,?,10,0,'cancelled'), (5,3,?,8,2,'open')
                """, week, week.plusDays(1), previous, week, week);
        jdbc.update("INSERT INTO appointments VALUES (1,1,'booked'), (2,1,'cancelled'), (3,4,'cancelled')");

        assertEquals(14, service.report(week).missingDays().size());
        int refreshed = tx.execute(status -> service.backfill(previous, end));
        assertEquals(14, refreshed);
        var result = service.report(week);
        assertTrue(result.missingDays().isEmpty());
        Map<Integer, OperationsWeeklyService.Department> rows = result.departments().stream()
                .collect(Collectors.toMap(OperationsWeeklyService.Department::deptId, Function.identity()));
        var medicine = rows.get(1);
        assertEquals(2, medicine.current().appointments());
        assertEquals(40, medicine.current().totalSlots());
        assertEquals(new BigDecimal("50.00"), medicine.current().cancellationRate());
        assertEquals(new BigDecimal("50.00"), medicine.current().utilizationRate());
        assertEquals(new BigDecimal("25.00"), medicine.previous().utilizationRate());
        assertEquals(new BigDecimal("100.00"), rows.get(2).current().cancellationRate());
        assertNull(rows.get(2).current().utilizationRate());

        tx.executeWithoutResult(status -> service.backfill(previous, end));
        assertEquals(result, service.report(week));
        jdbc.update("DELETE FROM schedules WHERE schedule_id = 5");
        tx.executeWithoutResult(status -> service.backfill(week, week));
        assertEquals(2, service.report(week).departments().size());
    }
}
