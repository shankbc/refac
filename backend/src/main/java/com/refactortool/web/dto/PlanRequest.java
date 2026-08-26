package com.refactortool.web.dto;

import com.refactortool.analysis.model.AnalysisResult;

public record PlanRequest(AnalysisResult analysis, String instructions) {
}
