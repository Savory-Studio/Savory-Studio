package com.apg.promociones.apg_api.repository;

import com.apg.promociones.apg_api.model.Restaurant;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface RestaurantRepository extends JpaRepository<Restaurant, Integer> {
    List<Restaurant> findByOwnerIdOrderByCreationDateDesc(Integer ownerId);

    /**
     * APG-83: loads the restaurant with a PostgreSQL row lock ({@code SELECT ... FOR UPDATE} /
     * {@code FOR NO KEY UPDATE}) so concurrent promotion publications for the same restaurant are
     * serialized without blocking other restaurants. Must be called inside a transaction.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Restaurant r WHERE r.id = :id")
    Optional<Restaurant> findByIdForUpdate(@Param("id") Integer id);
}
