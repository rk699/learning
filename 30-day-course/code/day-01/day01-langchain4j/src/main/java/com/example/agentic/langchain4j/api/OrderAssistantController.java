package com.example.agentic.langchain4j.api;

import com.example.agentic.langchain4j.domain.OrderRecord;
import com.example.agentic.langchain4j.domain.OrderRepository;
import com.example.agentic.langchain4j.domain.OrderSupportReply;
import com.example.agentic.langchain4j.service.GuardedOrderAssistant;
import com.example.agentic.langchain4j.service.OrderAssistant;
import dev.langchain4j.model.chat.ChatModel;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collection;
import java.util.Map;

@RestController
@RequestMapping("/api/langchain4j")
public class OrderAssistantController {

    private final OrderRepository orderRepository;
    private final ChatModel chatModel;
    private final OrderAssistant orderAssistant;
    private final GuardedOrderAssistant guardedOrderAssistant;

    public OrderAssistantController(
            OrderRepository orderRepository,
            ChatModel chatModel,
            OrderAssistant orderAssistant,
            GuardedOrderAssistant guardedOrderAssistant) {
        this.orderRepository = orderRepository;
        this.chatModel = chatModel;
        this.orderAssistant = orderAssistant;
        this.guardedOrderAssistant = guardedOrderAssistant;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of(
                "module", "day01-langchain4j",
                "framework", "LangChain4j 1.25.0-beta35",
                "status", "UP");
    }

    @GetMapping("/orders")
    public Collection<OrderRecord> listOrders() {
        return orderRepository.findAll();
    }

    @GetMapping("/orders/{orderId}")
    public ResponseEntity<OrderRecord> getOrder(@PathVariable String orderId) {
        return orderRepository.findById(orderId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/raw")
    public Map<String, String> rawChat(
            @RequestParam(defaultValue = "Explain Agentic AI in two crisp sentences.") String prompt) {
        return Map.of("answer", chatModel.chat(prompt));
    }

    @PostMapping("/orders/assist")
    public OrderSupportReply assist(@Valid @RequestBody AssistRequest request) {
        return orderAssistant.assist(request.question());
    }

    @PostMapping("/orders/guarded-assist")
    public OrderSupportReply guardedAssist(@Valid @RequestBody AssistRequest request) {
        return guardedOrderAssistant.assist(request.question());
    }

    public record AssistRequest(@NotBlank(message = "question must not be blank") String question) {}
}
