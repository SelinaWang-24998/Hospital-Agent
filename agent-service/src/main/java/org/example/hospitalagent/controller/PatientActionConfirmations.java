package org.example.hospitalagent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.hospitalagent.agent.AgentQueryService.ChatResult;
import org.example.hospitalagent.client.HospitalApiClient;
import org.example.hospitalagent.tool.HospitalReadTools;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;

/** 为医院查询结果提供一次性操作确认，并在提交前重新核对记录。 */
@Service
public class PatientActionConfirmations {
    private static final String APPOINTMENTS = "/api/patient/appointment";
    private static final String WAITLIST = "/api/waitlist";

    private enum Action {
        CANCEL("cancel", "appointmentId"),
        EDIT_NOTES("edit_notes", "appointmentId"),
        CONFIRM_REASSIGN("confirm_reassign", "appointmentId"),
        REJECT_REASSIGN("reject_reassign", "appointmentId"),
        ACKNOWLEDGE_CANCEL("acknowledge_cancel", "appointmentId"),
        JOIN_WAITLIST("join_waitlist", "scheduleId"),
        LEAVE_WAITLIST("leave_waitlist", "waitId");

        private final String key;
        private final String idField;

        Action(String key, String idField) {
            this.key = key;
            this.idField = idField;
        }
    }

    private record Offer(String owner, Action action, long id, ObjectNode snapshot, Instant expires) {}
    private record Target(String type, long id) {}
    private final Map<String, Offer> offers = new LinkedHashMap<>();
    private final Set<Target> inProgress = new HashSet<>();
    private final HospitalApiClient hospital;
    private final HospitalReadTools reads;

    public PatientActionConfirmations(HospitalApiClient hospital, HospitalReadTools reads) {
        this.hospital = hospital;
        this.reads = reads;
    }

    /** 仅给可执行的选项签发确认码，确认码留在患者页面。 */
    public synchronized void attach(ChatResult result, String authorization) {
        if (!bearer(authorization) || !"completed".equals(result.status())) return;
        Instant now = Instant.now();
        offers.values().removeIf(offer -> !offer.expires().isAfter(now));
        String owner = fingerprint(authorization);
        for (JsonNode row : result.data()) {
            if (!(row instanceof ObjectNode item)) continue;
            switch (result.intent()) {
                case "manage_appointments" -> {
                    switch (result.parameters().path("action").asText()) {
                        case "cancel" -> offer(item, Action.CANCEL, owner, now);
                        case "edit_notes" -> offer(item, Action.EDIT_NOTES, owner, now);
                        case "review_changes" -> {
                            offer(item, Action.CONFIRM_REASSIGN, owner, now);
                            offer(item, Action.REJECT_REASSIGN, owner, now);
                            offer(item, Action.ACKNOWLEDGE_CANCEL, owner, now);
                        }
                        default -> { }
                    }
                }
                case "query_waitlist_schedules" -> offer(item, Action.JOIN_WAITLIST, owner, now);
                case "query_doctors" -> item.path("fullyBookedSchedules").forEach(schedule -> {
                    if (schedule instanceof ObjectNode bookedSchedule) {
                        offer(bookedSchedule, Action.JOIN_WAITLIST, owner, now);
                    }
                });
                case "query_waitlist_records" -> offer(item, Action.LEAVE_WAITLIST, owner, now);
                default -> { }
            }
        }
    }

    private void offer(ObjectNode item, Action action, String owner, Instant now) {
        var id = item.path(action.idField);
        if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0 || !eligible(action, item)) return;
        if (offers.size() >= 10_000) offers.remove(offers.keySet().iterator().next());
        String token = UUID.randomUUID().toString();
        offers.put(token, new Offer(owner, action, id.longValue(), snapshot(action, item), now.plusSeconds(120)));
        item.withObjectProperty("actionTokens").put(action.key, token);
    }

    private static boolean eligible(Action action, JsonNode item) {
        String status = item.path("status").asText();
        return switch (action) {
            case JOIN_WAITLIST -> item.path("canWaitlist").asBoolean() && item.path("workDate").isTextual()
                    && item.path("deptId").isIntegralNumber() && item.path("doctorId").isIntegralNumber()
                    && item.path("timeSlot").isIntegralNumber();
            case LEAVE_WAITLIST -> "waiting".equals(status);
            case CANCEL, EDIT_NOTES -> "pending".equals(status) || "booked".equals(status);
            case CONFIRM_REASSIGN, REJECT_REASSIGN -> "pending_patient_confirm".equals(status);
            case ACKNOWLEDGE_CANCEL -> "waiting_patient_action".equals(status);
        };
    }

    private static ObjectNode snapshot(Action action, ObjectNode item) {
        return switch (action) {
            case JOIN_WAITLIST -> item.deepCopy().retain("doctorId", "deptId", "workDate", "timeSlot");
            case LEAVE_WAITLIST -> item.deepCopy().retain("status", "doctorName", "deptName", "workDate", "timeSlotName");
            default -> item.deepCopy().retain("status", "doctorName", "deptName", "appointmentTime", "typeName",
                    "feeFinal", "sourceAppointmentTime", "sourceDoctorName");
        };
    }

    /** 领取确认码后读取实际目标状态，并只向预定医院路由提交一次。 */
    public String confirm(String token, String details, String auth) {
        if (!bearer(auth)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请以患者身份登录");
        Offer offer;
        Target target;
        synchronized (this) {
            offer = offers.get(token);
            if (offer == null || !offer.owner().equals(fingerprint(auth)) || !offer.expires().isAfter(Instant.now())) {
                throw conflict("操作确认已失效，请重新查询");
            }
            if (offer.action() == Action.EDIT_NOTES && details == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写预约备注");
            }
            target = new Target(offer.action().idField, offer.id());
            if (!inProgress.add(target)) throw conflict("该记录正在处理，请稍后查询处理结果");
            offers.remove(token);
        }
        try {
            recheck(offer, auth);
            return submit(offer, details, auth);
        } finally {
            synchronized (this) {
                inProgress.remove(target);
            }
        }
    }

    private void recheck(Offer offer, String auth) {
        var expected = offer.snapshot();
        JsonNode rows = switch (offer.action()) {
            case JOIN_WAITLIST -> {
                LocalDate date = LocalDate.parse(expected.path("workDate").asText());
                yield reads.waitlistSchedules(expected.path("deptId").intValue(),
                        expected.path("doctorId").longValue(), date, date, auth);
            }
            case LEAVE_WAITLIST -> reads.waitlist(auth);
            default -> reads.appointments(auth);
        };
        for (JsonNode row : rows) {
            if (row instanceof ObjectNode item && item.path(offer.action().idField).asLong() == offer.id()
                    && eligible(offer.action(), item) && expected.equals(snapshot(offer.action(), item))) {
                return;
            }
        }
        throw conflict("记录状态已变更，请重新查询");
    }

    private String submit(Offer offer, String details, String auth) {
        long id = offer.id();
        var appointment = Map.of("appointmentId", id);
        JsonNode result = switch (offer.action()) {
            case CANCEL -> hospital.request(HttpMethod.PUT, APPOINTMENTS + "/cancel", appointment, null, auth);
            case EDIT_NOTES -> hospital.request(HttpMethod.PUT, APPOINTMENTS + "/update-notes",
                    Map.of("appointmentId", id, "notes", details), null, auth);
            case CONFIRM_REASSIGN -> hospital.request(HttpMethod.PUT, APPOINTMENTS + "/confirm-reassign", appointment, null, auth);
            case REJECT_REASSIGN -> hospital.request(HttpMethod.PUT, APPOINTMENTS + "/reject-reassign", appointment, null, auth);
            case ACKNOWLEDGE_CANCEL -> hospital.request(HttpMethod.PUT, APPOINTMENTS + "/acknowledge-cancel", appointment, null, auth);
            case JOIN_WAITLIST -> hospital.request(HttpMethod.POST, WAITLIST + "/create", Map.of(),
                    Map.of("scheduleId", id), auth);
            case LEAVE_WAITLIST -> hospital.request(HttpMethod.POST, WAITLIST + "/cancel/" + id, Map.of(), null, auth);
        };
        if (result != null && result.path("code").asInt() == 400) {
            String message = result.path("message").asText("");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message.isBlank() ? "医院拒绝本次操作" : message);
        }
        if (result == null || !result.path("code").isIntegralNumber() || result.path("code").asInt() != 200) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "操作结果待核实，请查询最新记录");
        }
        if (result.path("data").isTextual()) return result.path("data").asText();
        return result.path("message").asText("操作成功");
    }

    private static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }

    private static boolean bearer(String auth) {
        return auth != null && auth.startsWith("Bearer ") && !auth.substring(7).isBlank();
    }

    private static String fingerprint(String auth) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(auth.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
