package com.refactortool.web.dto;

import com.refactortool.analysis.model.InfraSummary;

public record InfraPlanRequest(InfraSummary infraSummary, String instructions) {
}
