package com.tomatolive.support.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.support.dto.SupportDtos.DelayClassificationResult;
import com.tomatolive.support.dto.SupportDtos.SupportAskRequest;
import com.tomatolive.support.dto.SupportDtos.SupportAskResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.*;
import java.util.regex.Pattern;

/**
 * AI Customer Support service that answers order status, rider location, ETA, and delay questions
 * strictly from backend tool calls, with optional LLM tool-calling and a deterministic grounded fallback.
 */
@Service
public class AiSupportService {

    private static final Logger log = LoggerFactory.getLogger(AiSupportService.class);
    private static final Pattern BEARER_CREDENTIAL =
            Pattern.compile("(?i)\\bBearer\\s+[^\\s,;]+");
    private static final Pattern JWT_LIKE =
            Pattern.compile("\\b[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b");
    private static final Pattern EMAIL =
            Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern NAMED_CREDENTIAL =
            Pattern.compile("(?i)\\b(?:api[_ -]?key|password|secret|token)\\s*[:=]\\s*[^\\s,;]+");
    private static final Pattern PHONE_NUMBER =
            Pattern.compile("(?<!\\w)\\+?\\d[\\d(). -]{7,}\\d(?!\\w)");
    private static final Pattern COORDINATES =
            Pattern.compile("-?\\d{1,3}\\.\\d{4,}\\s*,\\s*-?\\d{1,3}\\.\\d{4,}");

    private final SupportToolsService toolsService;
    private final OrderRepository orderRepository;
    private final TomatoLiveProperties properties;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public AiSupportService(SupportToolsService toolsService,
                            OrderRepository orderRepository,
                            TomatoLiveProperties properties,
                            RestClient restClient,
                            ObjectMapper objectMapper) {
        this.toolsService = toolsService;
        this.orderRepository = orderRepository;
        this.properties = properties;
        this.restClient = restClient;
        this.objectMapper = objectMapper;
    }

    public SupportAskResponse ask(SupportAskRequest request, AuthenticatedUser caller) {
        UUID orderId = resolveOrderId(request.orderId(), caller);

        // Always execute authoritative backend verification & tool calls with ownership enforcement
        Map<String, Object> details = toolsService.getOrderDetails(orderId, caller);
        Map<String, Object> status = toolsService.getOrderStatus(orderId, caller);
        Map<String, Object> location = toolsService.getRiderLocation(orderId, caller);
        Map<String, Object> eta = toolsService.getOrderETA(orderId, caller);
        List<Map<String, Object>> timeline = toolsService.getOrderTimeline(orderId, caller);
        DelayClassificationResult delay = toolsService.classifyDelayReason(orderId, caller);

        List<String> toolsCalled = new ArrayList<>(List.of(
                "getOrderDetails", "getOrderStatus", "getRiderLocation",
                "getOrderETA", "getOrderTimeline", "classifyDelayReason"
        ));

        Map<String, Object> groundedContext = new LinkedHashMap<>();
        groundedContext.put("details", details);
        groundedContext.put("status", status);
        groundedContext.put("rider_location", location);
        groundedContext.put("eta", eta);
        groundedContext.put("timeline", timeline);
        groundedContext.put("delay_classification", delay);

        String orderStatus = String.valueOf(status.get("status"));
        Integer etaMinutes = (!"DELIVERED".equals(orderStatus) && !"CANCELLED".equals(orderStatus)
                && eta.get("eta_minutes") instanceof Number n) ? n.intValue() : null;

        String apiKey = properties.getAi().getApiKey();
        if (apiKey != null && !apiKey.isBlank() && !asksForExactLocation(request.question())) {
            try {
                String llmAnswer = callLlmWithGroundedTools(
                        request.question(), toLlmSafeContext(status, eta, delay));
                if (llmAnswer != null && !llmAnswer.isBlank()) {
                    return new SupportAskResponse(
                            orderId, llmAnswer, "llm_tool_grounded", true, properties.getAi().getModel(),
                            toolsCalled, orderStatus, etaMinutes, delay, groundedContext);
                }
            } catch (Exception ex) {
                log.warn("LLM provider unavailable, using deterministic grounded fallback ({})",
                        ex.getClass().getSimpleName());
            }
        }

        String deterministicAnswer = buildDeterministicAnswer(
                request.question(), orderStatus, details, location, eta, delay);

        return new SupportAskResponse(
                orderId, deterministicAnswer, "deterministic_grounded", false, "deterministic-rule-engine",
                toolsCalled, orderStatus, etaMinutes, delay, groundedContext);
    }

    private UUID resolveOrderId(UUID requestedOrderId, AuthenticatedUser caller) {
        if (requestedOrderId != null) {
            return requestedOrderId;
        }
        if (caller.getRole() == RoleName.CUSTOMER) {
            return orderRepository.findByCustomerIdOrderByCreatedAtDesc(caller.getActorId(), PageRequest.of(0, 1))
                    .stream()
                    .findFirst()
                    .map(OrderEntity::getId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NO_ORDERS_FOUND",
                            "No orders found for your customer account. Please supply order_id."));
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "ORDER_ID_REQUIRED",
                "order_id is required.");
    }

    private String callLlmWithGroundedTools(String question,
                                            Map<String, Object> safeContext) throws Exception {
        String baseUrl = properties.getAi().getBaseUrl();
        String url = baseUrl.endsWith("/") ? baseUrl + "chat/completions" : baseUrl + "/chat/completions";

        String systemPrompt = """
                You are Tomato Live's order support assistant.
                Strict rules:
                1. ONLY use facts returned by the provided backend tools/data.
                2. NEVER invent order status, rider coordinates, ETA, or dispatch state.
                3. If rider location or ETA is unavailable, state that explicitly.
                4. Be concise, accurate, and helpful.
                """;

        Map<String, Object> body = Map.of(
                "model", properties.getAi().getModel(),
                "temperature", 0.1,
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content",
                                "Customer question: " + redactSensitiveQuestion(question)
                                        + "\n\nGrounded backend facts:\n"
                                        + objectMapper.writeValueAsString(safeContext))
                )
        );

        String responseJson = restClient.post()
                .uri(url)
                .header("Authorization", "Bearer " + properties.getAi().getApiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);

        if (responseJson == null) {
            return null;
        }
        JsonNode root = objectMapper.readTree(responseJson);
        JsonNode content = root.path("choices").path(0).path("message").path("content");
        return content.isMissingNode() ? null : content.asText();
    }

    static Map<String, Object> toLlmSafeContext(Map<String, Object> status,
                                                 Map<String, Object> eta,
                                                 DelayClassificationResult delay) {
        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("status", status.get("status"));
        safe.put("payment_status", status.get("payment_status"));
        safe.put("dispatched", status.get("dispatched"));
        safe.put("eta_minutes", eta.get("eta_minutes"));
        safe.put("eta_method", eta.get("method"));
        safe.put("delay_category", delay.category().name());
        return safe;
    }

    private boolean asksForExactLocation(String question) {
        String normalized = question.toLowerCase(Locale.ROOT);
        return normalized.contains("where") || normalized.contains("location")
                || normalized.contains("coordinates") || normalized.contains("gps");
    }

    static String redactSensitiveQuestion(String question) {
        String redacted = BEARER_CREDENTIAL.matcher(question).replaceAll("[redacted credential]");
        redacted = NAMED_CREDENTIAL.matcher(redacted).replaceAll("[redacted credential]");
        redacted = JWT_LIKE.matcher(redacted).replaceAll("[redacted credential]");
        redacted = EMAIL.matcher(redacted).replaceAll("[redacted personal data]");
        redacted = COORDINATES.matcher(redacted).replaceAll("[redacted personal data]");
        return PHONE_NUMBER.matcher(redacted).replaceAll("[redacted personal data]");
    }

    private String buildDeterministicAnswer(String question,
                                            String orderStatus,
                                            Map<String, Object> details,
                                            Map<String, Object> location,
                                            Map<String, Object> eta,
                                            DelayClassificationResult delay) {
        String q = question.toLowerCase(Locale.ROOT);
        String paymentStatus = String.valueOf(details.get("payment_status"));
        boolean riderAvailable = Boolean.TRUE.equals(location.get("available"));
        Object etaMin = eta.get("eta_minutes");

        StringBuilder sb = new StringBuilder();
        sb.append("Order status: ").append(orderStatus)
                .append(" (payment: ").append(paymentStatus).append("). ");

        if (q.contains("where") || q.contains("location") || q.contains("rider")) {
            if (riderAvailable) {
                sb.append(String.format(Locale.US, "Your assigned rider is currently at coordinates (%.5f, %.5f). ",
                        ((Number) location.get("lat")).doubleValue(),
                        ((Number) location.get("lng")).doubleValue()));
            } else {
                sb.append("Live rider coordinates are unavailable: ").append(location.get("reason")).append(" ");
            }
        }

        if (q.contains("late") || q.contains("delay") || q.contains("why")) {
            sb.append("Delay diagnosis [").append(delay.category()).append("]: ")
                    .append(delay.summary()).append(" ");
        }

        if (q.contains("eta") || q.contains("time") || q.contains("when") || q.contains("arrive") || q.contains("long")) {
            if ("DELIVERED".equals(orderStatus) || "CANCELLED".equals(orderStatus)) {
                sb.append("Order is already ").append(orderStatus).append(". ");
            } else {
                sb.append("Estimated delivery time is approximately ").append(etaMin).append(" minute(s) ")
                        .append("(calculated via ").append(eta.get("method")).append("). ");
            }
        }

        // Always append concise summary if question didn't match specific keywords
        if (!q.contains("where") && !q.contains("location") && !q.contains("rider")
                && !q.contains("late") && !q.contains("delay") && !q.contains("why")
                && !q.contains("eta") && !q.contains("time") && !q.contains("when")) {
            sb.append(delay.summary()).append(" ");
            if (!"DELIVERED".equals(orderStatus) && !"CANCELLED".equals(orderStatus)) {
                sb.append("Estimated delivery time: ").append(etaMin).append(" minute(s).");
            }
        }

        return sb.toString().trim();
    }
}
