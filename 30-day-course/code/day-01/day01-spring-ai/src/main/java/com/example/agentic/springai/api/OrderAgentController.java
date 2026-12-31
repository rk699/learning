package com.example.agentic.springai.api;

import com.example.agentic.springai.domain.OrderRecord;
import com.example.agentic.springai.domain.OrderRepository;
import com.example.agentic.springai.domain.OrderSupportReply;
import com.example.agentic.springai.service.ManualToolLoopService;
import com.example.agentic.springai.service.OrderAgentService;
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
@RequestMapping("/api/spring-ai")
public class OrderAgentController {

    private final OrderRepository orderRepository;
    private final OrderAgentService orderAgentService;
    private final ManualToolLoopService manualToolLoopService;

    public OrderAgentController(
            OrderRepository orderRepository,
            OrderAgentService orderAgentService,
            ManualToolLoopService manualToolLoopService) {
        this.orderRepository = orderRepository;
        this.orderAgentService = orderAgentService;
        this.manualToolLoopService = manualToolLoopService;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of(
                "module", "day01-spring-ai",
                "framework", "Spring AI 1.1.8",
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
        return Map.of("answer", orderAgentService.rawChat(prompt));
    }

    @PostMapping("/orders/assist")
    public OrderSupportReply assist(@Valid @RequestBody AssistRequest request) {
        return orderAgentService.assist(request.question());
    }

    @PostMapping("/orders/manual-loop")
    public ManualToolLoopService.ManualLoopResult manualLoop(@Valid @RequestBody AssistRequest request) {
        return manualToolLoopService.runBoundedLoop(request.question());
    }

    public record AssistRequest(@NotBlank(message = "question must not be blank") String question) {}
}
