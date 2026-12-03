package com.ramesh.ecommerce.dto;

public record RazorpayOrderRequest(
        Long amount,
        String currency,
        String receipt
) {}