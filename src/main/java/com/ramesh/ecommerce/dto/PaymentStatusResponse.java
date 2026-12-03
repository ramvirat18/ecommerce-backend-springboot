package com.ramesh.ecommerce.dto;

import java.math.BigDecimal;

public record PaymentStatusResponse(
        Long localOrderId,
        String razorpayOrderId,
        String razorpayPaymentId,
        String status,
        BigDecimal amountRupees,
        String currency
) {}