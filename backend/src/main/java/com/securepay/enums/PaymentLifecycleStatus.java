package com.securepay.enums;

/** Safe presentation state; never authorizes or replaces the financial payment status. */
public enum PaymentLifecycleStatus {
    PROCESSING, UNDER_REVIEW, COMPLETED, UNSUCCESSFUL;

    public static PaymentLifecycleStatus from(PaymentStatus status, boolean pendingReview) {
        return switch (status) {
            case COMPLETED -> COMPLETED;
            case REJECTED -> UNSUCCESSFUL;
            case PENDING -> pendingReview ? UNDER_REVIEW : PROCESSING;
        };
    }
}
