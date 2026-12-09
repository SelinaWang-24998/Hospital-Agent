package org.example.hospitalagent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.hospitalagent.agent.AgentQueryService.ChatResult;
import org.example.hospitalagent.client.HospitalApiClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;

/** 将登录用户看到的排班绑定到短期一次性确认码。医院负责最终鉴权和扣号。 */
@Service
public class BookingConfirmations {
    private record Offer(String owner, int scheduleId, ObjectNode snapshot, Instant expires) {}
    private final Map<String, Offer> offers = new LinkedHashMap<>();
    private final HospitalApiClient hospital;
    public BookingConfirmations(HospitalApiClient hospital) { this.hospital = hospital; }

    /** 只给真实、可预约的查询结果签发确认码，缓存仅含凭证指纹和排班条件。 */
    public synchronized void attach(ChatResult result, String auth) {
        if (!"query_available_schedules".equals(result.intent()) || !bearer(auth)) return;
        Instant now = Instant.now();
        offers.values().removeIf(o -> !o.expires().isAfter(now));
        String owner = fingerprint(auth);
        for (JsonNode row : result.data()) {
            if (!(row instanceof ObjectNode item) || !item.path("scheduleId").canConvertToInt()
                    || item.path("scheduleId").asInt() <= 0 || !item.path("status").asText().equals("open")
                    || item.path("availableSlots").asInt() < 1) continue;
            ObjectNode snapshot = snapshot(item);
            if (!snapshot.hasNonNull("doctorId") || !snapshot.hasNonNull("workDate")
                    || !snapshot.hasNonNull("timeSlot") || !snapshot.hasNonNull("deptId")
                    || !snapshot.hasNonNull("appointmentTypeId")) continue;
            if (offers.size() >= 10000) offers.remove(offers.keySet().iterator().next());
            String key = UUID.randomUUID().toString();
            offers.put(key, new Offer(owner, item.path("scheduleId").intValue(), snapshot, now.plusSeconds(120)));
            item.put("confirmToken", key);
        }
    }

    private ObjectNode snapshot(ObjectNode item) {
        return item.deepCopy().retain("doctorId", "workDate", "timeSlot", "deptId", "roomId", "appointmentTypeId", "fee");
    }

    /** 原子领取后再请求医院，慢请求不占缓存锁。失败和超时也不重放写请求。 */
    public long confirm(String key, String auth) {
        if (!bearer(auth)) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先以患者身份登录");
        Offer offer;
        synchronized (this) {
            offer = offers.get(key);
            if (offer == null || !offer.expires().isAfter(Instant.now()) || !offer.owner().equals(fingerprint(auth))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "号源确认已失效，请重新查询");
            }
            offers.remove(key);
        }
        JsonNode detail = data(hospital.get("/api/patient/schedules/" + offer.scheduleId(), Map.of(), auth));
        if (!(detail instanceof ObjectNode item) || item.path("scheduleId").asInt() != offer.scheduleId()
                || !offer.snapshot().equals(snapshot(item)) || !"open".equals(item.path("status").asText())
                || item.path("availableSlots").asInt() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "号源已变更，请重新查询");
        }
        JsonNode id = data(hospital.createAppointment(offer.scheduleId(), offer.snapshot(), auth)).path("appointmentId");
        if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0)
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "预约结果待核实，请查看我的预约");
        return id.longValue();
    }

    private JsonNode data(JsonNode body) {
        if (body != null && body.path("code").asInt() == 400)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, body.path("message").asText("医院拒绝本次操作"));
        if (body == null || body.path("code").asInt() != 200 || !body.path("data").isObject())
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "医院响应异常，请查看我的预约");
        return body.get("data");
    }

    private boolean bearer(String auth) { return auth != null && auth.startsWith("Bearer ") && !auth.substring(7).isBlank(); }
    private String fingerprint(String auth) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(auth.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
