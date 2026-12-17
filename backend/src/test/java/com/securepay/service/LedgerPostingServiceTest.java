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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import com.securepay.entity.*;
import com.securepay.enums.*;
import com.securepay.repository.*;

class LedgerPostingServiceTest {
    private final TransferWorkflowService workflows=mock(TransferWorkflowService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final BankAccountRepository accounts = mock(BankAccountRepository.class);
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final LedgerAccountRepository ledgerAccounts = mock(LedgerAccountRepository.class);
    private final LedgerJournalRepository journals = mock(LedgerJournalRepository.class);
    private final LedgerEntryRepository entries = mock(LedgerEntryRepository.class);
    private final OutboxEventRepository events = mock(OutboxEventRepository.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final UUID actorId = UUID.fromString("80000000-0000-0000-0000-000000000000");
    private final UUID ownerId = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private User actor;
    private User owner;
    private BankAccount destination;
    private Payment payment;
    private LedgerAccount clearing;
    private LedgerAccount customer;
    private LedgerPostingService service;

    @BeforeEach
    void setUp() {
        actor = mock(User.class);
        owner = mock(User.class);
        when(actor.getId()).thenReturn(actorId);
        when(actor.getRole()).thenReturn(Role.ADMIN);
        when(actor.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(owner.getId()).thenReturn(ownerId);
        when(owner.getRole()).thenReturn(Role.CUSTOMER);
        when(owner.getStatus()).thenReturn(UserStatus.ACTIVE);
        destination = new BankAccount(owner, "00000000000000000001");
        ReflectionTestUtils.setField(destination, "id", UUID.randomUUID());
        payment = new Payment(actor, PaymentType.SIMULATED_FUNDING, null, destination, new BigDecimal("10.00"), "key", new byte[32]);
        ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(payment, "version", 0L);
        clearing = mock(LedgerAccount.class);
        customer = LedgerAccount.forCustomer(destination);
        when(payments.findByIdForUpdate(payment.getId())).thenReturn(Optional.of(payment));
        when(accounts.findOwnerIdById(destination.getId())).thenReturn(Optional.of(ownerId));
        when(users.findByIdForPaymentPosting(actorId)).thenReturn(Optional.of(actor));
        when(users.findByIdForPaymentPosting(ownerId)).thenReturn(Optional.of(owner));
        when(accounts.findByIdForUpdate(destination.getId())).thenReturn(Optional.of(destination));
        when(ledgerAccounts.findByCode("SIMULATED_CLEARING_EUR")).thenReturn(Optional.of(clearing));
        when(ledgerAccounts.findByBankAccountId(destination.getId())).thenReturn(Optional.of(customer));
        when(journals.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(payments.saveAndFlush(any())).thenAnswer(call -> {
            ReflectionTestUtils.setField(payment, "version", 1L);
            return payment;
        });
        when(transactions.getTransaction(any())).thenAnswer(call -> {
            TransactionDefinition definition = call.getArgument(0);
            assertThat(definition.getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            return mock(TransactionStatus.class);
        });
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                actorId.toString(), "unused", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        service = new LedgerPostingService(users, accounts, payments, ledgerAccounts, journals, entries, events, transactions, workflows);
    }

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    private BankAccount prepareTransfer() {
        when(actor.getRole()).thenReturn(Role.CUSTOMER);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                actorId.toString(), "unused", List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))));
        BankAccount source = new BankAccount(actor, "00000000000000000002");
        ReflectionTestUtils.setField(source, "id", UUID.fromString("00000000-0000-0000-0000-000000000002"));
        source.setBalance(new BigDecimal("20.00"));
        ReflectionTestUtils.setField(payment, "type", PaymentType.TRANSFER);
        ReflectionTestUtils.setField(payment, "sourceAccount", source);
        when(accounts.findOwnerIdById(source.getId())).thenReturn(Optional.of(actorId));
        when(accounts.findByIdForUpdate(source.getId())).thenReturn(Optional.of(source));
        when(ledgerAccounts.findByBankAccountId(source.getId())).thenReturn(Optional.of(LedgerAccount.forCustomer(source)));
        return source;
    }

    @Test
    void shouldPostTransferAndLockBothAccountsInUuidOrder() {
        BankAccount source = prepareTransfer();
        var response = service.postTransfer(actorId, payment.getId());
        assertThat(response.status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(response.sourceAccountId()).isEqualTo(source.getId());
        assertThat(source.getBalance()).isEqualByComparingTo("10.00");
        assertThat(destination.getBalance()).isEqualByComparingTo("10.00");
        ArgumentCaptor<UUID> locked = ArgumentCaptor.forClass(UUID.class);
        verify(accounts, times(2)).findByIdForUpdate(locked.capture());
        assertThat(locked.getAllValues()).containsExactlyElementsOf(List.of(source.getId(), destination.getId())
                .stream().sorted(java.util.Comparator.comparing(UUID::toString)).toList());
        verify(events).saveAndFlush(any());
    }

    @Test
    void shouldRejectInsufficientFundsWithoutChangingBalances() {
        BankAccount source = prepareTransfer();
        source.setBalance(new BigDecimal("5.00"));
        assertThat(service.postTransfer(actorId, payment.getId()).failureCode()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(source.getBalance()).isEqualByComparingTo("5.00");
        assertThat(destination.getBalance()).isEqualByComparingTo("0.00");
        verifyNoInteractions(journals, entries);
    }

    @Test
    void shouldRejectUnownedSourceAtPostingBoundary() {
        BankAccount source = prepareTransfer();
        when(accounts.findOwnerIdById(source.getId())).thenReturn(Optional.of(ownerId));
        assertThrows(com.securepay.exception.AccountNotFoundException.class,
                () -> service.postTransfer(actorId, payment.getId()));
        verifyNoInteractions(journals, entries, events);
    }

    @Test
    void shouldLockInPostgresUuidOrderAndPostBalancedEntriesWithEvent() {
        var response = service.postFunding(actorId, payment.getId());
        assertThat(response.status()).isEqualTo(PaymentStatus.COMPLETED);
        assertThat(destination.getBalance()).isEqualByComparingTo("10.00");
        var order = inOrder(payments, accounts, users);
        order.verify(payments).findByIdForUpdate(payment.getId());
        order.verify(accounts).findOwnerIdById(destination.getId());
        order.verify(users).findByIdForPaymentPosting(ownerId);
        order.verify(users).findByIdForPaymentPosting(actorId);
        order.verify(accounts).findByIdForUpdate(destination.getId());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerEntry>> lines = ArgumentCaptor.forClass(List.class);
        verify(entries).saveAllAndFlush(lines.capture());
        assertThat(lines.getValue()).extracting(LedgerEntry::getSide).containsExactly(EntrySide.DEBIT, EntrySide.CREDIT);
        assertThat(lines.getValue()).allSatisfy(line -> assertThat(line.getAmount()).isEqualByComparingTo("10.00"));
        ArgumentCaptor<OutboxEvent> event = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(events).saveAndFlush(event.capture());
        assertThat(event.getValue().getAggregateVersion()).isEqualTo(1);
        assertThat(event.getValue().getPayload()).containsEntry("amount", "10.00");
        verify(transactions).commit(any());
    }

    @Test
    void shouldReplayTerminalPaymentWithoutPostingAgain() {
        payment.complete();
        assertThat(service.postFunding(actorId, payment.getId()).status()).isEqualTo(PaymentStatus.COMPLETED);
        verifyNoInteractions(journals, entries, events);
    }

    @Test
    void shouldRejectInactiveAccountAndOverflowWithoutJournal() {
        destination.setStatus(AccountStatus.FROZEN);
        assertThat(service.postFunding(actorId, payment.getId()).failureCode()).isEqualTo("ACCOUNT_NOT_ACTIVE");
        verifyNoInteractions(journals, entries);
    }

    @Test
    void shouldRejectOverflow() {
        destination.setBalance(new BigDecimal("99999999999999999.99"));
        assertThat(service.postFunding(actorId, payment.getId()).failureCode()).isEqualTo("BALANCE_OVERFLOW");
        verifyNoInteractions(journals, entries);
    }

    @Test
    void shouldRejectIneligibleOwner() {
        when(owner.getStatus()).thenReturn(UserStatus.SUSPENDED);
        assertThat(service.postFunding(actorId, payment.getId()).failureCode()).isEqualTo("OWNER_NOT_ELIGIBLE");
        verifyNoInteractions(journals, entries);
    }

    @Test
    void shouldValidatePrincipalAndCurrentActorEligibility() {
        assertThrows(AccessDeniedException.class, () -> service.postFunding(ownerId, payment.getId()));
        when(actor.getRole()).thenReturn(Role.CUSTOMER);
        assertThrows(AccessDeniedException.class, () -> service.postFunding(actorId, payment.getId()));
        verifyNoInteractions(journals, entries);
    }

    @Test
    void shouldNotPostWhenOwnershipChangedBeforeAccountLock() {
        User changedOwner = mock(User.class);
        when(changedOwner.getId()).thenReturn(UUID.randomUUID());
        ReflectionTestUtils.setField(destination, "user", changedOwner);
        assertThrows(IllegalStateException.class, () -> service.postFunding(actorId, payment.getId()));
        verifyNoInteractions(journals, entries, events);
    }

    @Test
    void shouldNotExecuteCustomerTransfers() {
        ReflectionTestUtils.setField(payment, "type", PaymentType.TRANSFER);
        assertThrows(com.securepay.exception.PaymentNotFoundException.class,
                () -> service.postFunding(actorId, payment.getId()));
        verifyNoInteractions(journals, entries, events);
    }

    @Test
    void shouldRetryDeadlocksOnlyAfterRollback() {
        when(payments.findByIdForUpdate(payment.getId()))
                .thenThrow(new DataAccessResourceFailureException("deadlock", new SQLException("deadlock", "40P01")))
                .thenReturn(Optional.of(payment));
        assertThat(service.postFunding(actorId, payment.getId()).status()).isEqualTo(PaymentStatus.COMPLETED);
        verify(transactions).rollback(any());
        verify(transactions).commit(any());
    }

    @Test
    void shouldBoundSerializationRetries() {
        when(payments.findByIdForUpdate(payment.getId())).thenThrow(
                new DataAccessResourceFailureException("retry", new SQLException("retry", "40001")));
        assertThrows(DataAccessResourceFailureException.class, () -> service.postFunding(actorId, payment.getId()));
        verify(transactions, times(3)).rollback(any());
        verifyNoInteractions(journals, entries, events);
    }
}
