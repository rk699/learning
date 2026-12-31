package com.example.agentic.week1.service;

import com.example.agentic.week1.domain.OrderRecord;
import com.example.agentic.week1.guard.TriageIntegrityGuard;
import com.example.agentic.week1.tools.ValidatedOrderTools;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Week 1 Capstone triage service combining:
 * 1. Read-only validated @Tool calls
 * 2. <think> / code-fence sanitization
 * 3. Jakarta Bean Validation + bounded repair loop (max 2 retries)
 * 4. Post-LLM BigDecimal integrity verification
 * 5. Graceful deterministic fallback when Ollama is offline
 * 6. Reactive SSE explanation streaming
 */
@Service
public class RepairingTriageService {

    private static final Logger log = LoggerFactory.getLogger(RepairingTriageService.class);
    private static final int MAX_ATTEMPTS = 3; // 1 initial + up to 2 repair retries
    private static final Pattern ORDER_ID_EXTRACTOR = Pattern.compile("(?i)(ORD-\\d{4})");

    private static final String SYSTEM_PROMPT = """
            You are an enterprise B2B order triage assistant.
            Always call getOrderDetails and evaluateRefundEligibility before answering.
            Return ONLY a JSON object matching these exact fields:
            {
              "orderId": "ORD-1001",
              "summary": "1-2 factual sentences",
              "recommendedAction": "safe next step",
              "requiresHumanApproval": false,
              "policyDecisionCode": "AUTO_REVIEW_ELIGIBLE",
              "maxRefundFormatted": "2450.00 INR",
              "integrityCorrected": false,
              "usedFallback": false
            }
            Never invent prices, statuses, or policy decisions.
            """;

    private final ChatClient chatClient;
    private final ValidatedOrderTools orderTools;
    private final TriageIntegrityGuard integrityGuard;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final String modelName;

    public RepairingTriageService(
            ChatClient.Builder chatClientBuilder,
            ValidatedOrderTools orderTools,
            TriageIntegrityGuard integrityGuard,
            ObjectMapper objectMapper,
            Validator validator,
            @Value("${spring.ai.ollama.chat.options.model:qwen3:4b}") String modelName) {
        this.chatClient = chatClientBuilder.defaultSystem(SYSTEM_PROMPT).build();
        this.orderTools = orderTools;
        this.integrityGuard = integrityGuard;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.modelName = modelName;
    }

    public OrderRecord.OrderTriageResult triage(String question) {
        String extractedOrderId = extractOrderId(question);
        String prompt = "Customer question: " + question;
        OllamaChatOptions options = OllamaChatOptions.builder()
                .model(modelName)
                .temperature(0.0)
                .numCtx(4096)
                .build();

        String lastError = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                String currentPrompt = lastError == null
                        ? prompt
                        : prompt + "\nPrevious output failed validation: " + lastError
                                + "\nReturn ONLY valid JSON matching all required fields.";

                String raw = chatClient.prompt()
                        .options(options)
                        .user(currentPrompt)
                        .tools(orderTools)
                        .call()
                        .content();

                String cleanedJson = integrityGuard.cleanModelOutput(raw);
                OrderRecord.OrderTriageResult parsed = objectMapper.readValue(
                        cleanedJson, OrderRecord.OrderTriageResult.class);

                Set<ConstraintViolation<OrderRecord.OrderTriageResult>> violations = validator.validate(parsed);
                if (violations.isEmpty()) {
                    return integrityGuard.enforceAuthoritativePolicy(parsed);
                }
                lastError = violations.stream()
                        .map(v -> v.getPropertyPath() + " " + v.getMessage())
                        .collect(Collectors.joining("; "));
                log.warn("[Triage] Validation failed on attempt {}/{}: {}", attempt, MAX_ATTEMPTS, lastError);
            } catch (Exception ex) {
                lastError = ex.getMessage();
                log.warn("[Triage] Attempt {}/{} failed: {}", attempt, MAX_ATTEMPTS, lastError);
                // Short-circuit immediately on connection failure instead of waiting across retries
                if (isConnectionFailure(ex)) {
                    break;
                }
            }
        }

        log.warn("[Triage] Falling back to deterministic policy result for {}", extractedOrderId);
        return integrityGuard.deterministicFallback(extractedOrderId);
    }

    public Flux<String> streamExplanation(String question) {
        return chatClient.prompt()
                .system("Explain order details and refund eligibility clearly in plain text using verified tools only.")
                .user(question)
                .tools(orderTools)
                .stream()
                .content()
                .onErrorResume(ex -> Flux.just(
                        "Unable to reach local LLM (" + ex.getMessage() + "). "
                                + integrityGuard.deterministicFallback(extractOrderId(question)).summary()));
    }

    private static String extractOrderId(String text) {
        if (text == null) {
            return "UNKNOWN";
        }
        Matcher matcher = ORDER_ID_EXTRACTOR.matcher(text);
        return matcher.find() ? matcher.group(1).toUpperCase() : "UNKNOWN";
    }

    private static boolean isConnectionFailure(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            String name = cursor.getClass().getSimpleName();
            if (name.contains("Connect") || name.contains("ResourceAccess")) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }
}
