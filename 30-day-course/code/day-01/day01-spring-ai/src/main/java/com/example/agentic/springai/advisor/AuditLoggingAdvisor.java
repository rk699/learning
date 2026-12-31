package com.example.agentic.springai.advisor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.core.Ordered;

/**
 * Custom Spring AI middleware advisor (analogous to a Servlet Filter / Spring Interceptor)
 * that measures latency and records token usage around every synchronous LLM call.
 *
 * Notice we intentionally avoid logging full prompt text here to prevent accidental PII leaks.
 */
public class AuditLoggingAdvisor implements CallAdvisor {

    private static final Logger log = LoggerFactory.getLogger(AuditLoggingAdvisor.class);

    @Override
    public String getName() {
        return "AuditLoggingAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 100;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        long startNanos = System.nanoTime();
        int messageCount = request.prompt().getInstructions().size();
        log.info("[SpringAI] LLM request start | messages={}", messageCount);

        try {
            ChatClientResponse response = chain.nextCall(request);
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            logResponseSummary(response, elapsedMs);
            return response;
        } catch (RuntimeException ex) {
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
            log.error("[SpringAI] LLM request failed | elapsedMs={} | error={}",
                    elapsedMs, ex.getMessage());
            throw ex;
        }
    }

    private void logResponseSummary(ChatClientResponse clientResponse, long elapsedMs) {
        ChatResponse chatResponse = clientResponse != null ? clientResponse.chatResponse() : null;
        if (chatResponse == null) {
            log.warn("[SpringAI] LLM response empty | elapsedMs={}", elapsedMs);
            return;
        }
        ChatResponseMetadata metadata = chatResponse.getMetadata();
        Usage usage = metadata != null ? metadata.getUsage() : null;
        Integer promptTokens = usage != null ? usage.getPromptTokens() : null;
        Integer completionTokens = usage != null ? usage.getCompletionTokens() : null;
        log.info("[SpringAI] LLM request complete | elapsedMs={} | promptTokens={} | completionTokens={}",
                elapsedMs, promptTokens, completionTokens);
    }
}
