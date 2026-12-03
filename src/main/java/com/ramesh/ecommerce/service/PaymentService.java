package com.ramesh.ecommerce.service;

import com.ramesh.ecommerce.dto.*;
import com.ramesh.ecommerce.model.*;
import com.ramesh.ecommerce.repository.CartRepository;
import com.ramesh.ecommerce.repository.PaymentOrderRepository;
import com.ramesh.ecommerce.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PaymentService {

    private static final String CURRENCY = "INR";

    private final CartRepository cartRepository;
    private final UserRepository userRepository;
    private final PaymentOrderRepository paymentOrderRepository;

    @Value("${razorpay.key-id:}")
    private String keyId;

    @Value("${razorpay.key-secret:}")
    private String keySecret;

    @Transactional
    public CreatePaymentOrderResponse createOrder(String email) {
        requireConfigured();

        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found"
                ));

        Cart cart = cartRepository.findByUserId(user.getId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Your cart is empty"
                ));

        if (cart.getItems().isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Your cart is empty"
            );
        }

        BigDecimal total = BigDecimal.ZERO.setScale(2);

        PaymentOrder order = new PaymentOrder();
        order.setUser(user);
        order.setCurrency(CURRENCY);

        for (CartItem cartItem : cart.getItems()) {
            Product product = cartItem.getProduct();

            if (product.getPrice() == null
                    || product.getPrice() <= 0
                    || cartItem.getQuantity() == null
                    || cartItem.getQuantity() <= 0) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Cart contains an invalid product price or quantity"
                );
            }

            BigDecimal unitPrice = BigDecimal.valueOf(product.getPrice())
                    .setScale(2, RoundingMode.HALF_UP);

            BigDecimal lineTotal = unitPrice
                    .multiply(BigDecimal.valueOf(cartItem.getQuantity()))
                    .setScale(2, RoundingMode.HALF_UP);

            PaymentOrderItem item = new PaymentOrderItem();
            item.setProductId(product.getId());
            item.setProductName(product.getName());
            item.setUnitPrice(unitPrice);
            item.setQuantity(cartItem.getQuantity());
            item.setLineTotal(lineTotal);

            order.addItem(item);
            total = total.add(lineTotal);
        }

        long amountPaise;

        try {
            amountPaise = total.movePointRight(2).longValueExact();
        } catch (ArithmeticException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Cart total is too large"
            );
        }

        if (amountPaise <= 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Cart total must be positive"
            );
        }

        order.setAmount(total);
        paymentOrderRepository.saveAndFlush(order);

        String receipt = "shop_"
                + order.getId()
                + "_"
                + UUID.randomUUID().toString().substring(0, 8);

        RazorpayOrderResponse providerOrder = razorpay()
                .post()
                .uri("/orders")
                .body(new RazorpayOrderRequest(
                        amountPaise,
                        CURRENCY,
                        receipt
                ))
                .retrieve()
                .body(RazorpayOrderResponse.class);

        if (providerOrder == null
                || providerOrder.id() == null
                || !amountPaiseEquals(providerOrder.amount(), amountPaise)
                || !CURRENCY.equals(providerOrder.currency())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Payment provider returned an invalid order response"
            );
        }

        order.setRazorpayOrderId(providerOrder.id());
        paymentOrderRepository.save(order);

        return new CreatePaymentOrderResponse(
                order.getId(),
                providerOrder.id(),
                keyId,
                amountPaise,
                total,
                CURRENCY
        );
    }

    @Transactional
    public PaymentStatusResponse verifyPayment(
            String email,
            Long localOrderId,
            VerifyPaymentRequest request
    ) {
        requireConfigured();

        PaymentOrder order = paymentOrderRepository
                .findOwnedOrderForUpdate(localOrderId, email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Order not found"
                ));

        if (!safeEquals(
                order.getRazorpayOrderId(),
                request.razorpayOrderId()
        )) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Payment order does not match"
            );
        }

        if (!isValidSignature(
                request.razorpayOrderId(),
                request.razorpayPaymentId(),
                request.razorpaySignature()
        )) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid payment signature"
            );
        }

        if (order.getStatus() == PaymentOrderStatus.PAID) {
            if (!safeEquals(
                    order.getRazorpayPaymentId(),
                    request.razorpayPaymentId()
            )) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Order is already paid with another payment"
                );
            }

            return response(order);
        }

        RazorpayPaymentResponse payment = razorpay()
                .get()
                .uri("/payments/{paymentId}", request.razorpayPaymentId())
                .retrieve()
                .body(RazorpayPaymentResponse.class);

        long expectedPaise = order.getAmount()
                .movePointRight(2)
                .longValueExact();

        if (payment == null
                || !safeEquals(payment.id(), request.razorpayPaymentId())
                || !safeEquals(payment.orderId(), order.getRazorpayOrderId())
                || !amountPaiseEquals(payment.amount(), expectedPaise)
                || !CURRENCY.equals(payment.currency())
                || !Boolean.TRUE.equals(payment.captured())
                || !"captured".equalsIgnoreCase(payment.status())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Payment has not been captured or does not match this order"
            );
        }

        order.setRazorpayPaymentId(payment.id());
        order.setStatus(PaymentOrderStatus.PAID);
        order.setPaidAt(LocalDateTime.now());
        paymentOrderRepository.save(order);

        removePurchasedQuantitiesFromCart(order);

        return response(order);
    }

    private void removePurchasedQuantitiesFromCart(PaymentOrder order) {
        cartRepository.findByUserId(order.getUser().getId())
                .ifPresent(cart -> {
                    for (PaymentOrderItem purchased : order.getItems()) {
                        CartItem current = cart.getItems().stream()
                                .filter(item -> item.getProduct()
                                        .getId()
                                        .equals(purchased.getProductId()))
                                .findFirst()
                                .orElse(null);

                        if (current == null
                                || current.getQuantity() < purchased.getQuantity()) {
                            continue;
                        }

                        int remainder = current.getQuantity()
                                - purchased.getQuantity();

                        if (remainder == 0) {
                            cart.removeItem(current);
                        } else {
                            current.setQuantity(remainder);
                        }
                    }

                    cartRepository.save(cart);
                });
    }

    private PaymentStatusResponse response(PaymentOrder order) {
        return new PaymentStatusResponse(
                order.getId(),
                order.getRazorpayOrderId(),
                order.getRazorpayPaymentId(),
                order.getStatus().name(),
                order.getAmount(),
                order.getCurrency()
        );
    }

    private boolean isValidSignature(
            String orderId,
            String paymentId,
            String receivedSignature
    ) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");

            mac.init(new SecretKeySpec(
                    keySecret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"
            ));

            byte[] digest = mac.doFinal(
                    (orderId + "|" + paymentId)
                            .getBytes(StandardCharsets.UTF_8)
            );

            byte[] received = HexFormat.of().parseHex(receivedSignature);

            return MessageDigest.isEqual(digest, received);
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean amountPaiseEquals(Long actual, long expected) {
        return actual != null && actual == expected;
    }

    private boolean safeEquals(String expected, String actual) {
        return expected != null
                && actual != null
                && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    private RestClient razorpay() {
        return RestClient.builder()
                .baseUrl("https://api.razorpay.com/v1")
                .defaultHeaders(headers ->
                        headers.setBasicAuth(keyId, keySecret)
                )
                .build();
    }

    private void requireConfigured() {
        if (keyId == null
                || keyId.isBlank()
                || keySecret == null
                || keySecret.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Payment provider credentials are not configured"
            );
        }
    }
}