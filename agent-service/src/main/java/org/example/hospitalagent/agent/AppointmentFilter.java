package org.example.hospitalagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 本人预约的结构化查询条件，日期范围作用于就诊日。 */
record AppointmentFilter(String group, String order, LocalDate start, LocalDate end) {
    static final List<String> GROUPS = List.of("upcoming", "history", "all", "booked", "pending", "no_show",
            "completed", "cancelled", "refunded", "converted", "pending_patient_confirm", "waiting_patient_action");
    static final List<String> ORDERS = List.of("visitAsc", "visitDesc", "bookingDesc");
    private static final Set<String> HISTORY = Set.of("completed", "cancelled", "refunded", "converted", "no_show");

    static AppointmentFilter from(JsonNode args, ChatContext previous, String view) {
        String group = args.path("recordGroup").asText(previous == null ? null : previous.recordGroup());
        if (group == null) group = view.equals("all") ? "all" : "upcoming";
        String order = args.path("recordOrder").asText(previous == null ? null : previous.recordOrder());
        if (order == null) order = group.equals("upcoming") || group.equals("pending") ? "visitAsc" : "visitDesc";
        LocalDate start = date(args.path("startDate").asText(previous == null ? null : previous.startDate()));
        LocalDate end = date(args.path("endDate").asText(previous == null ? null : previous.endDate()));
        if (!GROUPS.contains(group) || !ORDERS.contains(order) || start != null && end != null && end.isBefore(start))
            throw invalid();
        return new AppointmentFilter(group, order, start, end);
    }

    private static LocalDate date(String value) {
        try { return value == null ? null : LocalDate.parse(value); }
        catch (DateTimeParseException ex) { throw invalid(); }
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "预约筛选条件格式异常");
    }

    boolean matches(ChatContext context) {
        return equals(from(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode(), context, "recent"));
    }

    /** 医院返回定宽的 yyyy年MM月dd日 和就诊时段；同日按上午、下午、晚上排序。 */
    List<JsonNode> select(JsonNode all, LocalDate today) {
        List<JsonNode> rows = new ArrayList<>();
        for (JsonNode row : all) {
            String status = row.path("status").asText("");
            String visit = row.path("appointmentTime").asText("").replace('年','-').replace('月','-').replace("日","");
            String day = visit.length() >= 10 ? visit.substring(0, 10) : "";
            LocalDate visitDay = null;
            try {
                if (!day.isEmpty()) visitDay = LocalDate.parse(day);
            } catch (DateTimeParseException ignored) {
                // 旧记录日期不可解析时仍可在无日期约束的历史查询中查看。
            }
            boolean included = switch (group) {
                case "upcoming" -> status.equals("booked") && visitDay != null && !visitDay.isBefore(today);
                case "history" -> HISTORY.contains(status);
                case "all" -> true;
                default -> group.equals(status);
            };
            if (included && (start == null || visitDay != null && !visitDay.isBefore(start))
                    && (end == null || visitDay != null && !visitDay.isAfter(end))) {
                ObjectNode record = row.deepCopy();
                if (visitDay != null) record.put("visitWeekday", "周" + "一二三四五六日".charAt(visitDay.getDayOfWeek().getValue() - 1));
                rows.add(record);
            }
        }
        String field = order.equals("bookingDesc") ? "bookingTime" : "appointmentTime";
        Comparator<String> direction = order.equals("visitAsc") ? Comparator.naturalOrder() : Comparator.reverseOrder();
        rows.sort(Comparator.comparing((JsonNode n) -> n.path(field).asText(null), Comparator.nullsLast(direction))
                .thenComparingLong(n -> n.path("appointmentId").asLong()));
        return rows;
    }

    void describe(ObjectNode page, JsonNode all) {
        page.put("recordGroup",group).put("recordOrder",order);
        if (start != null) page.put("startDate",start.toString());
        if (end != null) page.put("endDate",end.toString());
        ObjectNode counts = page.putObject("statusCounts");
        for (JsonNode row : all) {
            String status = row.path("status").asText("unknown");
            counts.put(status, counts.path(status).asInt() + 1);
        }
    }
}
