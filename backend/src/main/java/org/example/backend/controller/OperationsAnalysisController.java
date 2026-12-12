package org.example.backend.controller;

import org.example.backend.service.OperationsAnalysisService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** Exposes checked aggregate data through the existing administrator role rule. */
@RestController
@RequestMapping("/api/admin/operations-analysis")
public class OperationsAnalysisController {
    private final OperationsAnalysisService service;

    public OperationsAnalysisController(OperationsAnalysisService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<OperationsAnalysisService.Dataset> dataset(
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.read(from, to));
    }
}
