package com.example.agentic.week1.api;

import com.example.agentic.week1.domain.OrderRecord;
import com.example.agentic.week1.domain.OrderRepository;
import com.example.agentic.week1.service.RepairingTriageService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.util.Collection;

@RestController
@RequestMapping("/api/week1")
public class TriageController {

    private final OrderRepository orderRepository;
    private final RepairingTriageService triageService;

    public TriageController(OrderRepository orderRepository, RepairingTriageService triageService) {
        this.orderRepository = orderRepository;
        this.triageService = triageService;
    }

    @GetMapping("/orders")
    public Collection<OrderRecord> orders() {
        return orderRepository.findAll();
    }

    @PostMapping("/triage")
    public OrderRecord.OrderTriageResult triage(@Valid @RequestBody TriageRequest request) {
        return triageService.triage(request.question());
    }

    @GetMapping(value = "/triage/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> stream(@RequestParam String question) {
        return triageService.streamExplanation(question);
    }

    public record TriageRequest(@NotBlank String question) {}
}
