package com.example.agentic.langchain4j;

import com.example.agentic.langchain4j.config.ObservabilityConfig;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ObservabilityConfigTest {

    @Test
    void recordsStartTimestampAndHandlesResponseAndErrorSafely() {
        ChatModelListener listener = new ObservabilityConfig().auditChatModelListener();
        Map<Object, Object> attributes = new HashMap<>();

        ChatRequest chatRequest = ChatRequest.builder()
                .messages(List.of(UserMessage.from("Check ORD-1001")))
                .build();

        ChatModelRequestContext requestContext = mock(ChatModelRequestContext.class);
        when(requestContext.attributes()).thenReturn(attributes);
        when(requestContext.chatRequest()).thenReturn(chatRequest);

        ChatModelResponseContext responseContext = mock(ChatModelResponseContext.class);
        when(responseContext.attributes()).thenReturn(attributes);
        when(responseContext.chatResponse()).thenReturn(null);

        ChatModelErrorContext errorContext = mock(ChatModelErrorContext.class);
        when(errorContext.attributes()).thenReturn(attributes);
        when(errorContext.error()).thenReturn(new IllegalStateException("Ollama unavailable"));

        assertThatCode(() -> listener.onRequest(requestContext)).doesNotThrowAnyException();
        assertThat(attributes).containsKey("startNanos");
        assertThatCode(() -> listener.onResponse(responseContext)).doesNotThrowAnyException();
        assertThatCode(() -> listener.onError(errorContext)).doesNotThrowAnyException();
    }
}
