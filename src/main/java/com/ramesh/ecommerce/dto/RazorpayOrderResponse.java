package com.ramesh.ecommerce.dto;

public record RazorpayOrderResponse(
        String id,
        Long amount,
        String currency,
        String status
) {}