package com.example.agentic.langchain4j.config;

import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers a PII-safe ChatModelListener bean.
 * LangChain4j Spring Boot auto-configuration attaches every ChatModelListener bean
 * to auto-configured ChatModel beans automatically.
 */
@Configuration
public class ObservabilityConfig {

    private static final Logger log = LoggerFactory.getLogger(ObservabilityConfig.class);
    static final String START_NANOS_KEY = "startNanos";

    @Bean
    public ChatModelListener auditChatModelListener() {
        return new ChatModelListener() {
            @Override
            public void onRequest(ChatModelRequestContext requestContext) {
                requestContext.attributes().put(START_NANOS_KEY, System.nanoTime());
                int messageCount = requestContext.chatRequest() != null
                        && requestContext.chatRequest().messages() != null
                        ? requestContext.chatRequest().messages().size()
                        : 0;
                log.info("[LangChain4j] LLM request start | messages={}", messageCount);
            }

            @Override
            public void onResponse(ChatModelResponseContext responseContext) {
                long elapsedMs = computeElapsedMs(responseContext.attributes().get(START_NANOS_KEY));
                ChatResponse response = responseContext.chatResponse();
                TokenUsage usage = response != null ? response.tokenUsage() : null;
                Integer inputTokens = usage != null ? usage.inputTokenCount() : null;
                Integer outputTokens = usage != null ? usage.outputTokenCount() : null;
                log.info("[LangChain4j] LLM request complete | elapsedMs={} | inputTokens={} | outputTokens={}",
                        elapsedMs, inputTokens, outputTokens);
            }

            @Override
            public void onError(ChatModelErrorContext errorContext) {
                long elapsedMs = computeElapsedMs(errorContext.attributes().get(START_NANOS_KEY));
                String errorMessage = errorContext.error() != null
                        ? errorContext.error().getMessage()
                        : "unknown";
                log.error("[LangChain4j] LLM request failed | elapsedMs={} | error={}",
                        elapsedMs, errorMessage);
            }
        };
    }

    private static long computeElapsedMs(Object startNanosValue) {
        if (startNanosValue instanceof Long startNanos) {
            return (System.nanoTime() - startNanos) / 1_000_000L;
        }
        return -1L;
    }
}
