package com.securepay.repository;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import com.securepay.entity.FraudAssessment;
public interface FraudAssessmentRepository extends JpaRepository<FraudAssessment,UUID> {}
