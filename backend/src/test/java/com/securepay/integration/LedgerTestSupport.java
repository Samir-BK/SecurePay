package com.securepay.integration;

import java.math.BigDecimal;
import java.util.UUID;

import com.securepay.entity.*;
import com.securepay.enums.*;
import jakarta.persistence.EntityManager;

/** Test-only balanced funding fixture; no production payment execution is provided. */
final class LedgerTestSupport {
    private LedgerTestSupport() {}

    static void fund(EntityManager em, BankAccount account, BigDecimal amount) {
        var ledgers = em.createQuery("select a from LedgerAccount a where a.bankAccount.id = :id", LedgerAccount.class)
                .setParameter("id", account.getId()).getResultList();
        LedgerAccount customer;
        if (ledgers.isEmpty()) {
            customer = LedgerAccount.forCustomer(account);
            em.persist(customer);
        } else {
            customer = ledgers.getFirst();
        }
        LedgerAccount clearing = em.createQuery("select a from LedgerAccount a where a.code = :code", LedgerAccount.class)
                .setParameter("code", "SIMULATED_CLEARING_EUR").getSingleResult();
        Payment payment = new Payment(em.getReference(User.class, account.getUser().getId()),
                PaymentType.SIMULATED_FUNDING, null, account, amount, UUID.randomUUID().toString(), new byte[32]);
        em.persist(payment);
        LedgerJournal journal = new LedgerJournal(payment);
        em.persist(journal);
        em.persist(new LedgerEntry(journal, (short) 1, clearing, EntrySide.DEBIT, amount));
        em.persist(new LedgerEntry(journal, (short) 2, customer, EntrySide.CREDIT, amount));
        payment.complete();
        account.setBalance(account.getBalance().add(amount));
    }
}
