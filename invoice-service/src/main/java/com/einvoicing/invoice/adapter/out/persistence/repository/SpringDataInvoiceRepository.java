package com.einvoicing.invoice.adapter.out.persistence.repository;

import com.einvoicing.invoice.adapter.out.persistence.entity.InvoiceJpaEntity;
import com.einvoicing.invoice.domain.model.enums.InvoiceStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SpringDataInvoiceRepository extends JpaRepository<InvoiceJpaEntity, UUID> {

    boolean existsByInvoiceNumber(String invoiceNumber);

    Optional<InvoiceJpaEntity> findByInvoiceNumber(String invoiceNumber);

    interface StatusCount {
        InvoiceStatus getStatus();
        long getTotal();
    }

    @Query("""
            SELECT i.status AS status, COUNT(i) AS total
            FROM InvoiceJpaEntity i
            GROUP BY i.status
            """)
    List<StatusCount> countGroupedByStatus();
}
