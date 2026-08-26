package com.refactortool.analysis.model;

/** Path (relative to the infra repo root) plus full file content, for a deployment-relevant infra file. */
public record InfraFileContent(String path, String content) {
}
