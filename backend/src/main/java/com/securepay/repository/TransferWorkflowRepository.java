package com.securepay.repository;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import com.securepay.entity.TransferWorkflow;
public interface TransferWorkflowRepository extends JpaRepository<TransferWorkflow,UUID> {}
