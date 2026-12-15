package com.securepay.dto.response;

/** Service result metadata; controllers return only the existing PaymentResponse body. */
public record PaymentSubmission(PaymentResponse payment, boolean created) {}
