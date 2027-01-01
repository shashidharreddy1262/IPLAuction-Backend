package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.persistence.entity.TradeWindowNotice;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface TradeWindowNoticeRepository extends JpaRepository<TradeWindowNotice, Long> {
    interface Delivery {
        Long getId();
        String getRoomCode();
        String getAddress();
        Instant getClosesAt();
    }

    @Query("""
            select n.id as id, r.roomCode as roomCode, n.closesAt as closesAt,
                   coalesce(nullif(trim(t.googleEmail), ''), t.leaderboardEmail) as address
            from TradeWindowNotice n join TeamEntity t on t.id = n.teamId join t.room r
            where n.nextAttemptAt <= :now and n.closesAt > :now
              and (t.googleEmail is not null or t.leaderboardEmail is not null)
            order by n.nextAttemptAt, n.id
            """)
    List<Delivery> due(Instant now, Pageable page);

    // Commit a short lease before SMTP so simultaneous workers cannot claim the same delivery.
    @Transactional
    @Modifying
    @Query("""
            update TradeWindowNotice n set n.nextAttemptAt = :retryAt
            where n.id = :id and n.nextAttemptAt <= :now and n.closesAt > :now
            """)
    int claim(Long id, Instant now, Instant retryAt);

    @Transactional
    @Modifying
    @Query("update TradeWindowNotice n set n.sentAt = :now, n.nextAttemptAt = null where n.id = :id")
    void delivered(Long id, Instant now);
}
