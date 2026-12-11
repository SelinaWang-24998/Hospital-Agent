package org.example.backend.controller;

import jakarta.annotation.Resource;
import org.example.backend.dto.Result;
import org.example.backend.pojo.Appointment;
import org.example.backend.pojo.AppointmentType;
import org.example.backend.service.AppointmentService;
import org.example.backend.service.PatientService;
import org.example.backend.util.TokenUtil;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/fee")
public class FeeController {
    @Resource
    private AppointmentService appointmentTypeService;

    @Resource
    private AppointmentService appointmentService;

    @Resource
    private PatientService patientService;

    @Resource
    private TokenUtil tokenUtil;

    /**
     * 根据appointmentId获取对应的费用
     */
    @GetMapping("/{appointmentId}")
    public Result<Object> getFee(@PathVariable("appointmentId") Long appointmentId,
                                 @RequestHeader(value = "Authorization", required = false) String auth) {
        try {
            Appointment appointment = appointmentService.getById(appointmentId);
            if (!owns(appointment, auth)) {
                return Result.error(404, "预约不存在或无权查看");
            }

            // 只返回所需字段
            Map<String, Object> result = new HashMap<>();
            result.put("appointmentId", appointment.getAppointmentId());
            result.put("feeOriginal", appointment.getFeeOriginal());
            result.put("feeFinal", appointment.getFeeFinal());

            return Result.success(result);

        } catch (Exception e) {
            return Result.error("查询费用失败：" + e.getMessage());
        }
    }


    /**
     * 根据挂号ID计算费用并写回数据库
     */
    @PostMapping("/{appointmentId}")
    public Result<Object> calculateFee(@PathVariable Long appointmentId,
                                       @RequestHeader(value = "Authorization", required = false) String auth) {
        if (!owns(appointmentService.getById(appointmentId), auth)) {
            return Result.error(404, "预约不存在或无权操作");
        }
        return appointmentService.calculateFee(appointmentId);
    }

    /** 费用详情和重算使用同一个患者归属校验。 */
    private boolean owns(Appointment appointment, String auth) {
        if (appointment == null) return false;
        Long userId = tokenUtil.resolveUserIdFromToken(tokenUtil.extractToken(auth, null));
        return userId != null && appointment.getPatientId().equals(patientService.getPatientIdByUserId(userId));
    }

    /**
     * 获取相关费用
     */
    @GetMapping("/type_amount")
    public Result<List<Map<String, Object>>> getAllAppointmentTypes() {
        try {
            List<AppointmentType> list = appointmentTypeService.getAllAppointmentTypes();

            // 只返回前端关心的字段
            List<Map<String, Object>> result = list.stream()
                    .map(type -> {
                        Map<String, Object> map = new HashMap<>();
                        map.put("appointmentTypeId", type.getAppointmentTypeId());
                        map.put("appointmentType", type.getTypeName());
                        map.put("fee", type.getFeeAmount());
                        return map;
                    })
                    .collect(Collectors.toList());

            return Result.success(result);
        } catch (Exception e) {
            return Result.error("获取预约类型失败: " + e.getMessage());
        }
    }
}
