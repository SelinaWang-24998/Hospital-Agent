package org.example.backend.controller;

import org.example.backend.service.OperationsWeeklyService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/** The existing /api/admin/** security rule protects reports and explicit backfills. */
@RestController
@RequestMapping("/api/admin/operations-weekly")
public class OperationsWeeklyController {
    private final OperationsWeeklyService service;

    public OperationsWeeklyController(OperationsWeeklyService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<OperationsWeeklyService.Report> report(@RequestParam(required = false) LocalDate weekStart) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.report(weekStart));
    }

    /** An administrator explicitly submits the date range from the report page. */
    @PostMapping("/backfill")
    public Map<String, Integer> backfill(@RequestBody Backfill request) {
        return Map.of("refreshedDays", service.backfill(request.from(), request.to()));
    }

    public record Backfill(LocalDate from, LocalDate to) {}
}
