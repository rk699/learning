package com.example.agentic.langchain4j.config;

import com.example.agentic.langchain4j.service.GuardedOrderAssistant;
import com.example.agentic.langchain4j.tools.OrderSupportTools;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Programmatic AiServices configuration demonstrating explicit safety guardrails:
 * 1. Explicit tool allow-list (.tools(orderSupportTools))
 * 2. Bounded loop (.maxToolCallingRoundTrips(4))
 * 3. Recoverable handling when a small local model hallucinates a tool name
 */
@Configuration
public class ManualModelConfig {

    private static final Logger log = LoggerFactory.getLogger(ManualModelConfig.class);
    private static final int MAX_TOOL_ROUND_TRIPS = 4;

    @Bean
    public GuardedOrderAssistant guardedOrderAssistant(
            ChatModel chatModel,
            OrderSupportTools orderSupportTools) {
        return AiServices.builder(GuardedOrderAssistant.class)
                .chatModel(chatModel)
                .tools(orderSupportTools)
                .maxToolCallingRoundTrips(MAX_TOOL_ROUND_TRIPS)
                .hallucinatedToolNameStrategy(request -> {
                    log.warn("[LangChain4j] Model hallucinated unknown tool: {}", request.name());
                    return ToolExecutionResultMessage.from(
                            request,
                            "ERROR: Tool '" + request.name() + "' does not exist. "
                                    + "Use only getOrderDetails or evaluateRefundEligibility.");
                })
                .build();
    }
}
