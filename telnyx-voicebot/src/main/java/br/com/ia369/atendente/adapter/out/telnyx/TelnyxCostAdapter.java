package br.com.ia369.atendente.adapter.out.telnyx;

import br.com.ia369.atendente.domain.model.CallCost;
import br.com.ia369.atendente.domain.port.CostGateway;
import com.telnyx.sdk.client.TelnyxClient;
import com.telnyx.sdk.models.sessionanalysis.EventNode;
import com.telnyx.sdk.models.sessionanalysis.SessionAnalysisRetrieveParams;
import com.telnyx.sdk.models.sessionanalysis.SessionAnalysisRetrieveResponse;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Component
public class TelnyxCostAdapter implements CostGateway {

    private static final Logger log = LoggerFactory.getLogger(TelnyxCostAdapter.class);

    private final TelnyxClient client;
    private final MeterRegistry meterRegistry;

    public TelnyxCostAdapter(TelnyxClient client, MeterRegistry meterRegistry) {
        this.client = client;
        this.meterRegistry = meterRegistry;
    }

    @Override
    @Retry(name = "telnyxApi")
    @CircuitBreaker(name = "telnyxApi")
    public Optional<CallCost> fetchSessionCost(String callSessionId) {
        if (callSessionId == null || callSessionId.isBlank()) {
            return Optional.empty();
        }
        try {
            SessionAnalysisRetrieveResponse response = client.sessionAnalysis().retrieve(
                    SessionAnalysisRetrieveParams.builder()
                            .recordType("call-session")
                            .eventId(callSessionId)
                            .maxDepth(3L)
                            .includeChildren(true)
                            .build()
            );

            SessionAnalysisRetrieveResponse.Cost topCost = response.cost();
            BigDecimal total = topCost != null ? TelnyxParsingUtils.parseBigDecimal(topCost.total()) : null;
            String currency = topCost != null && topCost.currency() != null ? topCost.currency() : "USD";

            CostAccumulator acc = new CostAccumulator();
            if (response.root() != null) {
                walkNode(response.root(), acc);
                if (total == null && response.root().cost() != null) {
                    total = TelnyxParsingUtils.parseBigDecimal(response.root().cost().cumulativeCost());
                }
            }

            if (total == null && acc.byProduct.isEmpty()) {
                return Optional.empty();
            }

            Map<String, Object> breakdown = new LinkedHashMap<>(acc.byProduct);
            return Optional.of(new CallCost(
                    total != null ? total : acc.telephony.add(acc.ai),
                    currency,
                    acc.telephony,
                    acc.ai,
                    "FINAL",
                    breakdown
            ));
        } catch (RuntimeException e) {
            meterRegistry.counter("telnyx_api_errors_total",
                    "endpoint", "session_analysis",
                    "code", e.getClass().getSimpleName()
            ).increment();
            log.warn("Erro ao consultar custo da sessão {}: {}", callSessionId, e.getMessage());
            return Optional.empty();
        }
    }

    private void walkNode(EventNode node, CostAccumulator acc) {
        String product = node.product() != null ? node.product().toLowerCase() : "unknown";
        if (node.cost() != null) {
            BigDecimal eventCost = TelnyxParsingUtils.parseBigDecimal(node.cost().eventCost());
            if (eventCost != null) {
                acc.byProduct.merge(product, eventCost, BigDecimal::add);
                if (isAiProduct(product)) {
                    acc.ai = acc.ai.add(eventCost);
                } else {
                    acc.telephony = acc.telephony.add(eventCost);
                }
            }
        }
        if (node.children() != null) {
            for (EventNode child : node.children()) {
                walkNode(child, acc);
            }
        }
    }

    private boolean isAiProduct(String product) {
        return product.contains("ai") || product.contains("inference") || product.contains("assistant")
                || product.contains("stt") || product.contains("tts");
    }

    private static final class CostAccumulator {
        BigDecimal telephony = BigDecimal.ZERO;
        BigDecimal ai = BigDecimal.ZERO;
        final Map<String, BigDecimal> byProduct = new LinkedHashMap<>();
    }
}

