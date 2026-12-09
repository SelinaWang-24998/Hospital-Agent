package org.example.backend.dto;

import lombok.Data;

/**
 * 创建预约请求参数
 */
@Data
public class AppointmentCreateParam {
    private Long patientId;              // 患者ID（必填）
    private Integer scheduleId;          // 排班ID（必填）
    private String notes;                // 备注信息（可选）
    private ExpectedSchedule expectedSchedule;

    /** 在预约事务中核对患者点选卡片时看到的排班。 */
    public record ExpectedSchedule(Long doctorId, Integer deptId, Integer roomId, java.time.LocalDate workDate,
                                   Integer timeSlot, Integer appointmentTypeId, java.math.BigDecimal fee) {
        public boolean matches(org.example.backend.pojo.Schedule schedule) {
            return equals(new ExpectedSchedule(schedule.getDoctorId(), schedule.getDeptId(), schedule.getRoomId(),
                    schedule.getWorkDate(), schedule.getTimeSlot(), schedule.getAppointmentTypeId(), fee));
        }
    }
}
