package com.example.transaction_ledger.repository;

import com.example.transaction_ledger.entity.OutboxEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /** The next batch for the publisher: oldest first, only events not yet sent. */
    List<OutboxEvent> findTop100ByPublishedAtIsNullOrderByIdAsc();
}
