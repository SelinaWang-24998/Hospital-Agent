package org.example.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Profiles source records inside the hospital and returns checked department-day counts. */
@Service
public class OperationsAnalysisService {
    private static final Set<String> SCHEDULE_STATUSES = Set.of("open", "full", "cancelled");
    private static final Set<String> APPOINTMENT_STATUSES = Set.of("pending", "booked", "cancelled", "completed",
            "no_show", "pending_patient_confirm", "waiting_patient_action", "converted");
    private static final Set<String> ACTIVE_STATUSES = Set.of("pending", "booked", "pending_patient_confirm");
    private final JdbcTemplate jdbc;

    public OperationsAnalysisService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Read the selected days and an equally long preceding window in the same snapshot. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Dataset read(LocalDate from, LocalDate to) {
        if (from == null && to == null) {
            from = OperationsWeeklyService.lastWeekStart();
            to = from.plusDays(6);
        }
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        if (from == null || to == null || from.getYear() < 1001 || from.isAfter(to) || !to.isBefore(today)
                || ChronoUnit.DAYS.between(from, to) >= 31) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择最多 31 个已结束的自然日");
        }
        LocalDate previousFrom = from.minusDays(ChronoUnit.DAYS.between(from, to) + 1);
        LocalDate previousTo = from.minusDays(1);
        Map<Long, DayDepartment> schedules = new HashMap<>();
        Map<DayDepartment, Counts> counts = new LinkedHashMap<>();
        Profile scheduleProfile = jdbc.query("""
                SELECT s.schedule_id, s.work_date, s.dept_id, d.dept_name, s.doctor_id, s.time_slot, s.room_id,
                       s.max_slots, s.available_slots, s.status
                FROM schedules s LEFT JOIN departments d ON d.dept_id = s.dept_id
                WHERE s.work_date BETWEEN ? AND ? ORDER BY s.schedule_id
                """, (ResultSetExtractor<Profile>) rows -> readSchedules(rows, schedules, counts), previousFrom, to);
        Profile appointmentProfile = jdbc.query("""
                SELECT a.appointment_id, a.schedule_id, a.patient_id, a.appointment_status
                FROM appointments a JOIN schedules s ON s.schedule_id = a.schedule_id
                WHERE s.work_date BETWEEN ? AND ? ORDER BY a.appointment_id
                """, (ResultSetExtractor<Profile>) rows -> readAppointments(rows, schedules, counts), previousFrom, to);
        List<Daily> daily = counts.entrySet().stream().map(entry -> {
            DayDepartment key = entry.getKey();
            Counts value = entry.getValue();
            return new Daily(key.day(), key.departmentId(), key.name(), value.appointments, value.cancellations,
                    value.capacity, value.occupied);
        }).toList();
        return new Dataset(from, to, previousFrom, previousTo, List.of(scheduleProfile, appointmentProfile), daily);
    }

    private Profile readSchedules(ResultSet rows, Map<Long, DayDepartment> schedules,
                                  Map<DayDepartment, Counts> counts) throws SQLException {
        var profile = new QualityCheck("排班", rows);
        var keys = new HashSet<ScheduleKey>();
        while (rows.next()) {
            if (profile.hasMissing(rows)) continue;
            long id = rows.getLong("schedule_id");
            LocalDate day = rows.getObject("work_date", LocalDate.class);
            int departmentId = rows.getInt("dept_id");
            long doctorId = rows.getLong("doctor_id");
            int slot = rows.getInt("time_slot");
            int roomId = rows.getInt("room_id");
            int capacity = rows.getInt("max_slots");
            int available = rows.getInt("available_slots");
            String status = rows.getString("status");
            if (id < 1 || departmentId < 1 || doctorId < 1 || roomId < 1 || slot < 0 || slot > 2) {
                profile.anomaly("排班标识无效或时段超出范围");
                continue;
            }
            if (capacity < 0 || available < 0 || available > capacity || !SCHEDULE_STATUSES.contains(status)) {
                profile.anomaly("号源容量、剩余量或排班状态无效");
                continue;
            }
            if (schedules.containsKey(id) || !keys.add(new ScheduleKey(doctorId, day, slot, roomId))) {
                profile.duplicate("排班编号或医生、日期、时段、诊室组合重复");
                continue;
            }
            var key = new DayDepartment(day, departmentId, rows.getString("dept_name").strip());
            schedules.put(id, key);
            Counts values = counts.computeIfAbsent(key, ignored -> new Counts());
            if (!"cancelled".equals(status)) {
                values.capacity += capacity;
                values.occupied += capacity - available;
            }
        }
        return profile.result();
    }

    private Profile readAppointments(ResultSet rows, Map<Long, DayDepartment> schedules,
                                     Map<DayDepartment, Counts> counts) throws SQLException {
        var profile = new QualityCheck("预约", rows);
        var ids = new HashSet<Long>();
        var active = new HashSet<AppointmentKey>();
        while (rows.next()) {
            if (profile.hasMissing(rows)) continue;
            long id = rows.getLong("appointment_id");
            long scheduleId = rows.getLong("schedule_id");
            long patientId = rows.getLong("patient_id");
            String status = rows.getString("appointment_status");
            DayDepartment key = schedules.get(scheduleId);
            if (id < 1 || patientId < 1 || key == null || !APPOINTMENT_STATUSES.contains(status)) {
                profile.anomaly("预约标识、状态或关联排班无效");
                continue;
            }
            if (!ids.add(id) || (ACTIVE_STATUSES.contains(status) && !active.add(new AppointmentKey(patientId, scheduleId)))) {
                profile.duplicate("预约编号或同一患者和排班的有效预约重复");
                continue;
            }
            Counts value = counts.get(key);
            value.appointments++;
            if ("cancelled".equals(status)) value.cancellations++;
        }
        return profile.result();
    }

    /** Discover selected field names and SQL types and count empty values for each column. */
    private static final class QualityCheck {
        private final String source;
        private final List<String> names = new ArrayList<>();
        private final List<String> types = new ArrayList<>();
        private final long[] missing;
        private final Map<String, Long> reasons = new LinkedHashMap<>();
        private long total;
        private long missingRows;
        private long duplicates;
        private long anomalies;

        QualityCheck(String source, ResultSet rows) throws SQLException {
            this.source = source;
            var metadata = rows.getMetaData();
            missing = new long[metadata.getColumnCount()];
            for (int index = 1; index <= missing.length; index++) {
                names.add(metadata.getColumnLabel(index));
                types.add(metadata.getColumnTypeName(index));
            }
        }

        boolean hasMissing(ResultSet row) throws SQLException {
            total++;
            boolean incomplete = false;
            for (int index = 0; index < missing.length; index++) {
                Object value = row.getObject(index + 1);
                if (value == null || value instanceof String text && text.isBlank()) {
                    missing[index]++;
                    incomplete = true;
                }
            }
            if (incomplete) missingRows++;
            return incomplete;
        }

        void duplicate(String reason) {
            duplicates++;
            reasons.merge(reason, 1L, Long::sum);
        }

        void anomaly(String reason) {
            anomalies++;
            reasons.merge(reason, 1L, Long::sum);
        }

        Profile result() {
            var fields = new ArrayList<Field>();
            for (int index = 0; index < missing.length; index++) {
                fields.add(new Field(names.get(index), types.get(index), missing[index]));
            }
            return new Profile(source, total, total - missingRows - duplicates - anomalies,
                    missingRows, duplicates, anomalies, fields, reasons);
        }
    }

    private record ScheduleKey(long doctorId, LocalDate day, int slot, int roomId) {}
    private record AppointmentKey(long patientId, long scheduleId) {}
    private record DayDepartment(LocalDate day, int departmentId, String name) {}
    private static final class Counts {
        long appointments;
        long cancellations;
        long capacity;
        long occupied;
    }

    public record Dataset(LocalDate from, LocalDate to, LocalDate previousFrom, LocalDate previousTo,
                          List<Profile> quality, List<Daily> daily) {}
    public record Field(String name, String sqlType, long missing) {}
    public record Profile(String source, long rows, long accepted, long missingRows, long duplicates, long anomalies,
                          List<Field> fields, Map<String, Long> reasons) {}
    public record Daily(LocalDate day, int departmentId, String department, long appointments, long cancellations,
                        long capacity, long occupied) {}
}
