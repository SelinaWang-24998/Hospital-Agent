package org.example.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Rebuilds daily department facts and compares two full calendar weeks. */
@Service
public class OperationsWeeklyService {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final String REBUILD_DAY = """
            INSERT INTO operations_daily_department
                (work_date, dept_id, dept_name, appointments, cancellations, total_slots, occupied_slots)
            SELECT ?, facts.dept_id, d.dept_name, SUM(facts.appointments), SUM(facts.cancellations),
                   SUM(facts.total_slots), SUM(facts.occupied_slots)
            FROM (
                SELECT s.dept_id, 0 AS appointments, 0 AS cancellations,
                       SUM(CASE WHEN s.status IN ('open', 'full') THEN GREATEST(s.max_slots, 0) ELSE 0 END) AS total_slots,
                       SUM(CASE WHEN s.status IN ('open', 'full')
                                THEN GREATEST(s.max_slots - GREATEST(s.available_slots, 0), 0)
                                ELSE 0 END) AS occupied_slots
                FROM schedules s WHERE s.work_date = ? GROUP BY s.dept_id
                UNION ALL
                SELECT s.dept_id, COUNT(*), SUM(CASE WHEN a.appointment_status = 'cancelled' THEN 1 ELSE 0 END), 0, 0
                FROM schedules s JOIN appointments a ON a.schedule_id = s.schedule_id
                WHERE s.work_date = ? GROUP BY s.dept_id
            ) facts JOIN departments d ON d.dept_id = facts.dept_id
            GROUP BY facts.dept_id, d.dept_name
            """;
    private final JdbcTemplate jdbc;

    public OperationsWeeklyService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public static LocalDate lastWeekStart() {
        return LocalDate.now(SHANGHAI).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
    }

    /** Recalculate both complete weeks each morning to pick up late status changes. */
    @Scheduled(cron = "0 15 3 * * *", zone = "Asia/Shanghai")
    @Transactional
    public void refreshRecentWeeks() {
        LocalDate week = lastWeekStart();
        backfill(week.minusWeeks(1), week.plusDays(6));
    }

    /** Replace complete day partitions atomically, including days whose source rows were removed. */
    @Transactional
    public int backfill(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to) || to.isAfter(LocalDate.now(SHANGHAI).minusDays(1))
                || from.isBefore(to.minusDays(30))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择最多 31 个已结束的自然日");
        }
        int refreshedDays = 0;
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            // The unique day row serializes overlapping refreshes, including the first run.
            jdbc.update("""
                    INSERT INTO operations_daily_run (work_date) VALUES (?)
                    ON DUPLICATE KEY UPDATE refreshed_at = CURRENT_TIMESTAMP(3)
                    """, day);
            jdbc.update("DELETE FROM operations_daily_department WHERE work_date = ?", day);
            jdbc.update(REBUILD_DAY, day, day, day);
            refreshedDays++;
        }
        return refreshedDays;
    }

    /** Report coverage independently of activity so an empty day remains distinguishable from a missing ETL run. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report report(LocalDate weekStart) {
        if (weekStart == null) weekStart = lastWeekStart();
        if (weekStart.getDayOfWeek() != DayOfWeek.MONDAY || weekStart.isAfter(lastWeekStart())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择已结束自然周的周一");
        }
        LocalDate previousStart = weekStart.minusWeeks(1);
        LocalDate weekEnd = weekStart.plusDays(6);
        var completedDays = new HashSet<>(jdbc.query("""
                SELECT work_date FROM operations_daily_run WHERE work_date BETWEEN ? AND ?
                """, (rs, row) -> rs.getObject(1, LocalDate.class), previousStart, weekEnd));
        var missingDays = new ArrayList<LocalDate>();
        for (LocalDate day = previousStart; !day.isAfter(weekEnd); day = day.plusDays(1)) {
            if (!completedDays.contains(day)) missingDays.add(day);
        }
        List<Department> departments = missingDays.isEmpty() ? jdbc.query("""
                SELECT r.dept_id, COALESCE(d.dept_name, MAX(r.dept_name)) AS dept_name,
                       SUM(CASE WHEN work_date >= ? THEN appointments ELSE 0 END) AS current_appointments,
                       SUM(CASE WHEN work_date >= ? THEN cancellations ELSE 0 END) AS current_cancellations,
                       SUM(CASE WHEN work_date >= ? THEN total_slots ELSE 0 END) AS current_capacity,
                       SUM(CASE WHEN work_date >= ? THEN occupied_slots ELSE 0 END) AS current_occupied,
                       SUM(CASE WHEN work_date < ? THEN appointments ELSE 0 END) AS previous_appointments,
                       SUM(CASE WHEN work_date < ? THEN cancellations ELSE 0 END) AS previous_cancellations,
                       SUM(CASE WHEN work_date < ? THEN total_slots ELSE 0 END) AS previous_capacity,
                       SUM(CASE WHEN work_date < ? THEN occupied_slots ELSE 0 END) AS previous_occupied
                FROM operations_daily_department r LEFT JOIN departments d ON d.dept_id = r.dept_id
                WHERE work_date BETWEEN ? AND ?
                GROUP BY r.dept_id, d.dept_name ORDER BY r.dept_id
                """, (rs, index) -> new Department(rs.getInt("dept_id"), rs.getString("dept_name"),
                        Metrics.from(rs.getLong("current_appointments"), rs.getLong("current_cancellations"),
                                rs.getLong("current_capacity"), rs.getLong("current_occupied")),
                        Metrics.from(rs.getLong("previous_appointments"), rs.getLong("previous_cancellations"),
                                rs.getLong("previous_capacity"), rs.getLong("previous_occupied"))),
                weekStart, weekStart, weekStart, weekStart, weekStart, weekStart, weekStart, weekStart, previousStart, weekEnd)
                : List.of();
        return new Report(weekStart, weekEnd, previousStart, weekStart.minusDays(1), missingDays, departments);
    }

    public record Report(LocalDate weekStart, LocalDate weekEnd, LocalDate previousStart, LocalDate previousEnd,
                         List<LocalDate> missingDays, List<Department> departments) {}
    public record Department(int deptId, String deptName, Metrics current, Metrics previous) {}
    public record Metrics(long appointments, long cancellations, long totalSlots, long occupiedSlots,
                          BigDecimal cancellationRate, BigDecimal utilizationRate) {
        static Metrics from(long appointments, long cancellations, long slots, long occupied) {
            return new Metrics(appointments, cancellations, slots, occupied,
                    percent(cancellations, appointments), percent(occupied, slots));
        }

        private static BigDecimal percent(long numerator, long denominator) {
            if (denominator == 0) return null;
            return BigDecimal.valueOf(numerator).movePointRight(2)
                    .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP);
        }
    }
}
