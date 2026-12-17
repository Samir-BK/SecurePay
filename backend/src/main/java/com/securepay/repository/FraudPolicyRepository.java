package com.securepay.repository;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import com.securepay.entity.FraudPolicy;
public interface FraudPolicyRepository extends JpaRepository<FraudPolicy,String> {}
