package com.einvoicing.payment.application.service;

import com.einvoicing.payment.application.port.out.PaymentProvider;
import com.einvoicing.payment.application.port.out.dto.PaymentProviderResult;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@Service
public class ResilientPaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(ResilientPaymentGateway.class);

    private final PaymentProvider paymentProvider;

    public ResilientPaymentGateway(PaymentProvider paymentProvider) {
        this.paymentProvider = paymentProvider;
    }

    @Retry(name = "paymentProvider", fallbackMethod = "chargeFallback")
    @CircuitBreaker(name = "paymentProvider")
    @TimeLimiter(name = "paymentProvider")
    public CompletableFuture<PaymentProviderResult> charge(
            UUID invoiceId, String invoiceNumber, BigDecimal amount, String currency) {
        return CompletableFuture.supplyAsync(() ->
                paymentProvider.charge(invoiceId, invoiceNumber, amount, currency));
    }

    public CompletableFuture<PaymentProviderResult> chargeFallback(
            UUID invoiceId, String invoiceNumber, BigDecimal amount, String currency, Throwable ex) {
        log.warn("FALLBACK triggered for invoice {}: {}", invoiceId, ex.toString());
        return CompletableFuture.completedFuture(
                PaymentProviderResult.failure("payment provider unavailable: " + ex.getMessage()));
    }
}