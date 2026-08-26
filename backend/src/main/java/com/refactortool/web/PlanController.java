package com.refactortool.web;

import com.refactortool.planner.AiPlannerClient;
import com.refactortool.web.dto.ErrorResponse;
import com.refactortool.web.dto.InfraPlanRequest;
import com.refactortool.web.dto.PlanRequest;
import com.refactortool.web.dto.PlanResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class PlanController {

    private final AiPlannerClient aiPlannerClient;

    public PlanController(AiPlannerClient aiPlannerClient) {
        this.aiPlannerClient = aiPlannerClient;
    }

    @PostMapping("/plan")
    public PlanResponse plan(@RequestBody PlanRequest request) {
        if (request.analysis() == null) {
            throw new IllegalArgumentException("analysis is required — call /api/analyze first");
        }
        String markdown = aiPlannerClient.generateRefactorPlan(request.analysis(), request.instructions());
        return new PlanResponse(markdown);
    }

    @PostMapping("/infra-plan")
    public PlanResponse infraPlan(@RequestBody InfraPlanRequest request) {
        if (request.infraSummary() == null) {
            throw new IllegalArgumentException(
                    "infraSummary is required — call /api/analyze with infraRepoUrl/infraRepoPath first");
        }
        String markdown = aiPlannerClient.generateAwsTerraformPlan(request.infraSummary(), request.instructions());
        return new PlanResponse(markdown);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleBadRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse(e.getMessage()));
    }

    @ExceptionHandler(UnsupportedOperationException.class)
    public ResponseEntity<ErrorResponse> handleNotImplemented(UnsupportedOperationException e) {
        return ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED).body(new ErrorResponse(e.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ErrorResponse> handlePlannerFailure(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorResponse(e.getMessage()));
    }
}
