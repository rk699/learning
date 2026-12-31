package com.example.agentic.springai.service;

import com.example.agentic.springai.advisor.AuditLoggingAdvisor;
import com.example.agentic.springai.domain.OrderSupportReply;
import com.example.agentic.springai.tools.OrderLookupTools;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * High-level Spring AI agent service using fluent ChatClient, Advisor chain,
 * declarative @Tool execution, and structured Java record output (.entity()).
 */
@Service
public class OrderAgentService {

    private static final String SYSTEM_PROMPT = """
            You are an enterprise B2B order support triage assistant.
            Rules:
            1. Always call getOrderDetails and evaluateRefundEligibility before answering.
            2. Never invent order statuses, amounts, currencies, or policy decisions.
            3. Copy policyDecisionCode and requiresHumanApproval faithfully from evaluateRefundEligibility.
            4. Keep summary concise (1-2 sentences) and factual.
            5. Recommend safe next steps only; you cannot execute refunds yourself.
            """;

    private final ChatClient chatClient;
    private final OrderLookupTools orderLookupTools;
    private final String modelName;

    public OrderAgentService(
            ChatClient.Builder chatClientBuilder,
            OrderLookupTools orderLookupTools,
            @Value("${spring.ai.ollama.chat.options.model:qwen3:4b}") String modelName) {
        this.orderLookupTools = orderLookupTools;
        this.modelName = modelName;
        this.chatClient = chatClientBuilder
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(new AuditLoggingAdvisor())
                .build();
    }

    public OrderSupportReply assist(String userQuestion) {
        OllamaChatOptions options = OllamaChatOptions.builder()
                .model(modelName)
                .temperature(0.0)
                .numCtx(4096)
                .build();

        return chatClient.prompt()
                .options(options)
                .user(userQuestion)
                .tools(orderLookupTools)
                .call()
                .entity(OrderSupportReply.class);
    }

    public String rawChat(String userQuestion) {
        return chatClient.prompt()
                .user(userQuestion)
                .call()
                .content();
    }
}
