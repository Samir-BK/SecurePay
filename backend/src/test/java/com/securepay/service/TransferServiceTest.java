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
import com.securepay.exception.*;
import com.securepay.mapper.PaymentMapper;
import com.securepay.repository.*;

class TransferServiceTest {
    private final TransferWorkflowService workflows=mock(TransferWorkflowService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final BankAccountRepository accounts = mock(BankAccountRepository.class);
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final LedgerPostingService posting = mock(LedgerPostingService.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final UUID actorId = UUID.randomUUID();
    private final UUID sourceId = UUID.fromString("80000000-0000-0000-0000-000000000001");
    private final UUID destinationId = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private User actor;
    private Payment existing;
    private TransferService service;

    @BeforeEach
    void setUp() {
        actor = mock(User.class);
        when(actor.getId()).thenReturn(actorId);
        when(actor.getRole()).thenReturn(Role.CUSTOMER);
        when(actor.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(users.findByIdForPaymentPosting(actorId)).thenReturn(Optional.of(actor));
        BankAccount source = new BankAccount(actor, "00000000000000000001");
        BankAccount destination = new BankAccount(actor, "00000000000000000002");
        ReflectionTestUtils.setField(source, "id", sourceId);
        ReflectionTestUtils.setField(destination, "id", destinationId);
        when(accounts.findOwnerIdById(sourceId)).thenReturn(Optional.of(actorId));
        when(accounts.findByIdForAcceptance(sourceId)).thenReturn(Optional.of(source));
        when(accounts.findByIdForAcceptance(destinationId)).thenReturn(Optional.of(destination));
        existing = new Payment(actor, PaymentType.TRANSFER, source, destination, BigDecimal.ONE,
                "key", new TransferRequest(sourceId, destinationId, BigDecimal.ONE, "key").hash(actorId));
        ReflectionTestUtils.setField(existing, "id", UUID.randomUUID());
        when(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(actorId, PaymentType.TRANSFER, "key"))
                .thenReturn(Optional.empty());
        when(payments.saveAndFlush(any())).thenReturn(existing);
        when(posting.postTransfer(actorId, existing.getId())).thenReturn(PaymentMapper.toResponse(existing));
        when(transactions.getTransaction(any())).thenAnswer(call -> mock(TransactionStatus.class));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                actorId.toString(), "unused", List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))));
        service = new TransferService(users, accounts, payments, posting, transactions, workflows);
    }

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    @Test
    void shouldLockAcceptanceAccountsInUuidOrderAndCommitBeforePosting() {
        assertThat(service.transfer(actorId, sourceId, destinationId, BigDecimal.ONE, "key").id()).isEqualTo(existing.getId());
        var order = inOrder(accounts, payments, transactions, posting);
        order.verify(accounts).findByIdForAcceptance(destinationId);
        order.verify(accounts).findByIdForAcceptance(sourceId);
        order.verify(payments).saveAndFlush(any());
        order.verify(transactions).commit(any());
        order.verify(posting).postTransfer(actorId, existing.getId());
    }

    @Test
    void shouldRejectUnownedOrMissingSourceWithoutIntent() {
        when(accounts.findOwnerIdById(sourceId)).thenReturn(Optional.of(UUID.randomUUID()));
        assertThrows(AccountNotFoundException.class, () -> service.transfer(actorId, sourceId, destinationId, BigDecimal.ONE, "key"));
        when(accounts.findOwnerIdById(sourceId)).thenReturn(Optional.empty());
        assertThrows(AccountNotFoundException.class, () -> service.transfer(actorId, sourceId, destinationId, BigDecimal.ONE, "key"));
        verify(payments, never()).saveAndFlush(any());
        verifyNoInteractions(posting);
    }

    @Test
    void shouldRejectSpoofedActorAndIneligibleCustomer() {
        assertThrows(AccessDeniedException.class, () -> service.transfer(UUID.randomUUID(), sourceId, destinationId, BigDecimal.ONE, "key"));
        when(actor.getRole()).thenReturn(Role.ADMIN);
        assertThrows(AccessDeniedException.class, () -> service.transfer(actorId, sourceId, destinationId, BigDecimal.ONE, "key"));
        verifyNoInteractions(posting);
    }

    @Test
    void shouldRejectConflictingIdempotencyKey() {
        when(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(actorId, PaymentType.TRANSFER, "key"))
                .thenReturn(Optional.of(existing));
        assertThrows(IdempotencyConflictException.class,
                () -> service.transfer(actorId, sourceId, destinationId, new BigDecimal("2"), "key"));
        verify(payments, never()).saveAndFlush(any());
        verifyNoInteractions(posting);
    }

    @Test
    void shouldRecoverConcurrentDuplicateAcceptanceAfterRollback() {
        when(payments.findByInitiatedByIdAndTypeAndIdempotencyKey(actorId, PaymentType.TRANSFER, "key"))
                .thenReturn(Optional.empty()).thenReturn(Optional.of(existing));
        when(payments.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate",
                new ConstraintViolationException("duplicate", new SQLException("duplicate", "23505"), "uk_payments_idempotency")));
        assertThat(service.transfer(actorId, sourceId, destinationId, BigDecimal.ONE, "key").id()).isEqualTo(existing.getId());
        verify(transactions).rollback(any());
        verify(transactions).commit(any());
    }
}
