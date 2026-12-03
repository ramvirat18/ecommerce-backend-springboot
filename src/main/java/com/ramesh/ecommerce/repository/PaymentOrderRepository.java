package com.ramesh.ecommerce.repository;

import com.ramesh.ecommerce.model.PaymentOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface PaymentOrderRepository extends JpaRepository<PaymentOrder, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select o from PaymentOrder o
            join fetch o.user
            where o.id = :id and o.user.email = :email
            """)
    Optional<PaymentOrder> findOwnedOrderForUpdate(
            @Param("id") Long id,
            @Param("email") String email
    );
}