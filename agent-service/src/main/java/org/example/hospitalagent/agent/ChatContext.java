package org.example.hospitalagent.agent;

import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/** 页面回传上一轮查询条件。游标仅用于定位当前患者已读到的预约。 */
public record ChatContext(@Size(max=40) String intent, @Size(max=80) String departmentKeyword,
                          @Size(max=80) String doctorKeyword, @Size(max=10) String startDate,
                          @Size(max=10) String endDate, @Size(max=64) List<@Size(max=80) String> choices,
                          @Size(max=40) String recordGroup, @Size(max=20) String recordOrder,
                          Long afterAppointmentId, @jakarta.validation.constraints.Positive Integer limit,
                          @Size(max=4) List<@Size(max=500) String> recentQuestions) {
    Map<String,Object> modelFields() {
        Map<String,Object> fields = new LinkedHashMap<>();
        fields.put("intent", intent);
        if (recentQuestions != null && !recentQuestions.isEmpty()) fields.put("recentQuestions", recentQuestions);
        if (departmentKeyword != null) fields.put("departmentKeyword", departmentKeyword);
        if (doctorKeyword != null) fields.put("doctorKeyword", doctorKeyword);
        if (startDate != null) fields.put("startDate", startDate);
        if (endDate != null) fields.put("endDate", endDate);
        if (choices != null && !choices.isEmpty()) fields.put("choices", choices);
        if (recordGroup != null) fields.put("recordGroup", recordGroup);
        if (recordOrder != null) fields.put("recordOrder", recordOrder);
        if (limit != null) fields.put("limit", limit);
        return fields;
    }
}
