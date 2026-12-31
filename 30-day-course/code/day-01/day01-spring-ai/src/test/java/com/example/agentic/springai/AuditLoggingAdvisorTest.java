package com.example.agentic.springai;

import com.example.agentic.springai.advisor.AuditLoggingAdvisor;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuditLoggingAdvisorTest {

    @Test
    void delegatesCallAndReturnsResponseUnchanged() {
        AuditLoggingAdvisor advisor = new AuditLoggingAdvisor();
        ChatClientRequest request = ChatClientRequest.builder()
                .prompt(new Prompt("Check ORD-1001"))
                .context(Map.of())
                .build();

        ChatResponse chatResponse = new ChatResponse(
                List.of(new Generation(new AssistantMessage("Order ORD-1001 is delivered."))));
        ChatClientResponse expected = ChatClientResponse.builder()
                .chatResponse(chatResponse)
                .context(Map.of())
                .build();

        CallAdvisorChain chain = mock(CallAdvisorChain.class);
        when(chain.nextCall(request)).thenReturn(expected);

        ChatClientResponse actual = advisor.adviseCall(request, chain);

        assertThat(actual).isSameAs(expected);
        assertThat(advisor.getName()).isEqualTo("AuditLoggingAdvisor");
        verify(chain).nextCall(request);
    }
}
