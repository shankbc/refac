package com.refactortool.planner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.refactortool.analysis.model.AnalysisResult;
import com.refactortool.analysis.model.InfraSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Adapter for OpenAI's Chat Completions API (and anything API-compatible with it — several
 * other providers, and local runners like Ollama/LM Studio, implement the same
 * {@code /chat/completions} shape, so {@code planner.openai.base-url} works for those too, not
 * only api.openai.com). Demonstrates that {@link AiPlannerClient} is a real swap point, not
 * just a claim: this and {@link CopilotSdkPlannerClient} share the exact same prompts (see
 * {@link PlannerPrompts}) and only differ in how they get a completion out of a model.
 *
 * <p>Activate with {@code planner.provider=openai}. Needs an API key via
 * {@code planner.openai.api-key} or the {@code OPENAI_API_KEY} environment variable — see
 * SETUP.md for the full walkthrough.
 *
 * <p>Uses the JDK's built-in {@link HttpClient} rather than adding an OpenAI SDK dependency —
 * Chat Completions is a single plain JSON POST, not worth a new dependency for.
 *
 * <p><b>Unlike {@link CopilotSdkPlannerClient}, this has not been verified against a live
 * account</b> (no OpenAI API key was available in the environment this was written in) — the
 * request/response shape matches OpenAI's published API docs, but test it against a real key
 * before relying on it.
 */
@Component
@ConditionalOnProperty(name = "planner.provider", havingValue = "openai")
public class OpenAiPlannerClient implements AiPlannerClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiPlannerClient.class);

    private final String apiKey;
    private final String model;
    private final String baseUrl;
    private final long timeoutSeconds;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiPlannerClient(
            @Value("${planner.openai.api-key:${OPENAI_API_KEY:}}") String apiKey,
            @Value("${planner.openai.model:gpt-5.6-sol}") String model,
            @Value("${planner.openai.base-url:https://api.openai.com/v1}") String baseUrl,
            @Value("${planner.openai.timeout-seconds:120}") long timeoutSeconds,
            ObjectMapper objectMapper) {
        this.apiKey = apiKey;
        this.model = model;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.timeoutSeconds = timeoutSeconds;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    @Override
    public String generateRefactorPlan(AnalysisResult analysisResult, String userInstructions) {
        String prompt = PlannerPrompts.buildPrompt(objectMapper, "Static analysis graph (JSON)", analysisResult, userInstructions);
        return complete(PlannerPrompts.REFACTOR_PLAN_SYSTEM_PROMPT, prompt);
    }

    @Override
    public String generateAwsTerraformPlan(InfraSummary infraSummary, String userInstructions) {
        String prompt = PlannerPrompts.buildPrompt(objectMapper, "Infra repo inventory (JSON)", infraSummary, userInstructions);
        return complete(PlannerPrompts.AWS_TERRAFORM_SYSTEM_PROMPT, prompt);
    }

    private String complete(String systemPrompt, String userPrompt) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                    "No OpenAI API key configured. Set planner.openai.api-key or the OPENAI_API_KEY " +
                    "environment variable — see SETUP.md.");
        }

        Map<String, Object> body = Map.of(
                "model", model,
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userPrompt)));

        try {
            String requestJson = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/chat/completions"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson))
                    .build();

            log.info("Calling OpenAI-compatible endpoint {} (model={})", baseUrl, model);
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException(
                        "OpenAI-compatible API returned HTTP " + response.statusCode() + ": " +
                        truncate(response.body(), 500) + ". Checklist: (1) planner.openai.api-key / " +
                        "OPENAI_API_KEY is a valid, unexpired key; (2) planner.openai.model (\"" + model +
                        "\") is a model your account can access; (3) planner.openai.base-url (\"" + baseUrl +
                        "\") is correct if you pointed this at a non-OpenAI provider.");
            }

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            if (contentNode.isMissingNode() || contentNode.asText().isBlank()) {
                throw new IllegalStateException(
                        "OpenAI-compatible API returned a response with no message content: " +
                        truncate(response.body(), 500));
            }
            return contentNode.asText();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Call to OpenAI-compatible endpoint failed: " + e.getMessage() +
                    ". Set planner.provider=local to fall back to the heuristic planner in the meantime.", e);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
