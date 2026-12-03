package com.ramesh.ecommerce.dto;

import java.math.BigDecimal;

public record CreatePaymentOrderResponse(
        Long localOrderId,
        String razorpayOrderId,
        String razorpayKeyId,
        Long amountPaise,
        BigDecimal amountRupees,
        String currency
) {}