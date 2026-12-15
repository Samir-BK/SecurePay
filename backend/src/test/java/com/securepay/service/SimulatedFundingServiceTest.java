package com.securepay.service;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import com.securepay.entity.*;
import com.securepay.enums.*;
import com.securepay.exception.IdempotencyConflictException;
import com.securepay.mapper.PaymentMapper;
import com.securepay.repository.*;

class SimulatedFundingServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final BankAccountRepository accounts = mock(BankAccountRepository.class);
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final LedgerPostingService posting = mock(LedgerPostingService.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final UUID actorId = UUID.randomUUID();
    private final UUID destinationId = UUID.randomUUID();
    private Payment existing;
    private SimulatedFundingService service;

    @BeforeEach
    void setUp() {
        User actor = mock(User.class);
        when(actor.getRole()).thenReturn(Role.ADMIN);
        when(actor.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(users.findByIdForPaymentPosting(actorId)).thenReturn(Optional.of(actor));
        BankAccount destination = new BankAccount(actor, "00000000000000000001");
        ReflectionTestUtils.setField(destination, "id", destinationId);
        when(accounts.findById(destinationId)).thenReturn(Optional.of(destination));
        existing = new Payment(actor, PaymentType.SIMULATED_FUNDING, null, destination, BigDecimal.ONE,
                "key", new FundingRequest(destinationId, BigDecimal.ONE, "key").hash(actorId));
        ReflectionTestUtils.setField(existing, "id", UUID.randomUUID());
        when(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(actorId, PaymentType.SIMULATED_FUNDING, "key"))
                .thenReturn(Optional.empty());
        when(payments.saveAndFlush(any())).thenReturn(existing);
        when(posting.postFunding(actorId, existing.getId())).thenReturn(PaymentMapper.toResponse(existing));
        when(transactions.getTransaction(any())).thenAnswer(call -> mock(TransactionStatus.class));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                actorId.toString(), "unused", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        service = new SimulatedFundingService(users, accounts, payments, posting, transactions);
    }

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    @Test
    void shouldCommitIntentBeforeInvokingPosting() {
        assertThat(service.fund(actorId, destinationId, BigDecimal.ONE, "key").id()).isEqualTo(existing.getId());
        var order = inOrder(payments, transactions, posting);
        order.verify(payments).saveAndFlush(any());
        order.verify(transactions).commit(any());
        order.verify(posting).postFunding(actorId, existing.getId());
    }

    @Test
    void shouldRecoverConcurrentIdempotencyInsertAfterRollback() {
        when(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(actorId, PaymentType.SIMULATED_FUNDING, "key"))
                .thenReturn(Optional.empty()).thenReturn(Optional.of(existing));
        when(payments.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate",
                new ConstraintViolationException("duplicate", new SQLException("duplicate", "23505"), "uk_payments_idempotency")));
        assertThat(service.fund(actorId, destinationId, BigDecimal.ONE, "key").id()).isEqualTo(existing.getId());
        verify(transactions).rollback(any());
        verify(transactions).commit(any());
        verify(payments).saveAndFlush(any());
    }

    @Test
    void shouldNotTreatOtherIntegrityFailuresAsIdempotencyRaces() {
        when(payments.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("different constraint",
                new ConstraintViolationException("failure", new SQLException("failure", "23505"), "different_constraint")));
        assertThrows(DataIntegrityViolationException.class,
                () -> service.fund(actorId, destinationId, BigDecimal.ONE, "key"));
        verifyNoInteractions(posting);
        verify(transactions).rollback(any());
    }

    @Test
    void shouldRejectDifferentRequestForExistingKey() {
        when(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(actorId, PaymentType.SIMULATED_FUNDING, "key"))
                .thenReturn(Optional.of(existing));
        assertThrows(IdempotencyConflictException.class,
                () -> service.fund(actorId, destinationId, new BigDecimal("2"), "key"));
        verifyNoInteractions(posting);
        verify(payments, never()).saveAndFlush(any());
    }

    @Test
    void shouldRejectWithoutAdminAuthenticationBeforeOpeningTransaction() {
        SecurityContextHolder.clearContext();
        assertThrows(AccessDeniedException.class,
                () -> service.fund(actorId, destinationId, BigDecimal.ONE, "key"));
        verifyNoInteractions(transactions, posting);
    }
}
