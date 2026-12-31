package com.example.agentic.springai.service;

import com.example.agentic.springai.tools.OrderLookupTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Low-level bounded agent loop demonstrating EXACTLY what Spring AI automates under the hood.
 * Disables internal tool auto-execution so we can enforce max iterations, audit every tool call,
 * and later insert human-in-the-loop approval checkpoints.
 */
@Service
public class ManualToolLoopService {

    private static final Logger log = LoggerFactory.getLogger(ManualToolLoopService.class);
    private static final int MAX_ITERATIONS = 4;

    private static final String SYSTEM_PROMPT = """
            You are an enterprise B2B order support triage assistant.
            Use the available tools to look up order details and refund eligibility before answering.
            Never fabricate prices, statuses, or policy decisions.
            """;

    private final ChatModel chatModel;
    private final ToolCallingManager toolCallingManager;
    private final OrderLookupTools orderLookupTools;
    private final String modelName;

    public ManualToolLoopService(
            ChatModel chatModel,
            OrderLookupTools orderLookupTools,
            @Value("${spring.ai.ollama.chat.options.model:qwen3:4b}") String modelName) {
        this.chatModel = chatModel;
        this.toolCallingManager = DefaultToolCallingManager.builder().build();
        this.orderLookupTools = orderLookupTools;
        this.modelName = modelName;
    }

    public ManualLoopResult runBoundedLoop(String userQuestion) {
        OllamaChatOptions options = OllamaChatOptions.builder()
                .model(modelName)
                .temperature(0.1)
                .numCtx(4096)
                .toolCallbacks(ToolCallbacks.from(orderLookupTools))
                .internalToolExecutionEnabled(false)
                .build();

        List<Message> initialMessages = List.of(
                new SystemMessage(SYSTEM_PROMPT),
                new UserMessage(userQuestion));

        Prompt prompt = new Prompt(initialMessages, options);
        ChatResponse response = chatModel.call(prompt);

        int iterations = 1;
        List<String> executedTools = new ArrayList<>();

        while (response.hasToolCalls() && iterations < MAX_ITERATIONS) {
            AssistantMessage assistantMessage = response.getResult().getOutput();
            for (AssistantMessage.ToolCall call : assistantMessage.getToolCalls()) {
                log.info("[ManualLoop] iteration={} tool={} args={}",
                        iterations, call.name(), call.arguments());
                executedTools.add(call.name() + "(" + call.arguments() + ")");
            }

            ToolExecutionResult toolResult = toolCallingManager.executeToolCalls(prompt, response);
            prompt = new Prompt(toolResult.conversationHistory(), options);
            response = chatModel.call(prompt);
            iterations++;
        }

        boolean stoppedByLimit = response.hasToolCalls();
        String finalAnswer = stoppedByLimit
                ? "ABORTED: Reached max tool-calling iterations (" + MAX_ITERATIONS + "). Please retry or escalate."
                : response.getResult().getOutput().getText();

        return new ManualLoopResult(finalAnswer, iterations, executedTools, stoppedByLimit);
    }

    public record ManualLoopResult(
            String finalAnswer,
            int iterations,
            List<String> toolCallsExecuted,
            boolean stoppedByLimit
    ) {}
}
