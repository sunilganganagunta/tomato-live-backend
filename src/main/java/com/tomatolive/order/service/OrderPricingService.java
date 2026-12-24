package com.tomatolive.order.service;

import com.tomatolive.config.TomatoLiveProperties;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Service
public class OrderPricingService {

    public static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999.99");
    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100");

    private final BigDecimal taxRatePercent;
    private final BigDecimal deliveryFee;

    public OrderPricingService(TomatoLiveProperties properties) {
        this.taxRatePercent = properties.getPricing().getTaxRatePercent();
        this.deliveryFee = properties.getPricing().getDeliveryFee();
        if (taxRatePercent == null || taxRatePercent.signum() < 0 ||
                taxRatePercent.compareTo(ONE_HUNDRED) > 0) {
            throw new IllegalStateException("ORDER_TAX_RATE_PERCENT must be between 0 and 100.");
        }
        if (deliveryFee == null || deliveryFee.signum() < 0 ||
                deliveryFee.setScale(2, RoundingMode.HALF_UP).compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalStateException("ORDER_DELIVERY_FEE must be a non-negative supported amount.");
        }
    }

    public PriceBreakdown calculate(BigDecimal subtotal) {
        BigDecimal normalizedSubtotal = normalize(subtotal);
        BigDecimal taxAmount = normalizedSubtotal.multiply(taxRatePercent)
                .divide(ONE_HUNDRED, 2, RoundingMode.HALF_UP);
        BigDecimal normalizedDeliveryFee = normalize(deliveryFee);
        BigDecimal total = normalize(normalizedSubtotal.add(taxAmount).add(normalizedDeliveryFee));
        return new PriceBreakdown(normalizedSubtotal, taxAmount, normalizedDeliveryFee, total);
    }

    public static BigDecimal normalize(BigDecimal amount) {
        BigDecimal normalized = amount.setScale(2, RoundingMode.HALF_UP);
        if (normalized.signum() < 0 || normalized.compareTo(MAX_AMOUNT) > 0) {
            throw new IllegalArgumentException("Amount is outside the supported order range.");
        }
        return normalized;
    }

    public record PriceBreakdown(BigDecimal subtotal, BigDecimal taxAmount,
                                 BigDecimal deliveryFee, BigDecimal total) {}
}
