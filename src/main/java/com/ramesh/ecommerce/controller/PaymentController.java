package com.ramesh.ecommerce.controller;

import com.ramesh.ecommerce.dto.CreatePaymentOrderResponse;
import com.ramesh.ecommerce.dto.PaymentStatusResponse;
import com.ramesh.ecommerce.dto.VerifyPaymentRequest;
import com.ramesh.ecommerce.service.PaymentService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;

    @PostMapping("/orders")
    public ResponseEntity<CreatePaymentOrderResponse> createOrder(
            Authentication authentication
    ) {
        return ResponseEntity.ok(
                paymentService.createOrder(authentication.getName())
        );
    }

    @PostMapping("/orders/{orderId}/verify")
    public ResponseEntity<PaymentStatusResponse> verifyPayment(
            Authentication authentication,
            @PathVariable Long orderId,
            @Valid @RequestBody VerifyPaymentRequest request
    ) {
        return ResponseEntity.ok(
                paymentService.verifyPayment(
                        authentication.getName(),
                        orderId,
                        request
                )
        );
    }
}