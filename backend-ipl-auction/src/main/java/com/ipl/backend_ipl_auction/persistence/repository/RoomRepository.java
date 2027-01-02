package com.ipl.backend_ipl_auction.persistence.repository;

import com.ipl.backend_ipl_auction.auction.model.League;
import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface RoomRepository extends JpaRepository<RoomEntity, Long> {
    Optional<RoomEntity> findByRoomCode(String roomCode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from RoomEntity r where r.roomCode = ?1")
    Optional<RoomEntity> lockByRoomCode(String roomCode);

    @EntityGraph(attributePaths = "fixtures")
    Optional<RoomEntity> findWithFixturesByRoomCode(String roomCode);

    @EntityGraph(attributePaths = "tradeWindows")
    Optional<RoomEntity> findWithTradeWindowsByRoomCode(String roomCode);

    @EntityGraph(attributePaths = "weeks")
    Optional<RoomEntity> findWithWeeksByRoomCode(String roomCode);

    interface Membership {
        League getLeague();
        String getRoomCode();
        String getStatus();
        String getDisplayName();
        String getRole();
        String getSubject();
    }

    @Query("""
            select r.roomCode as roomCode, s.auctionStatus as status, r.league as league,
                   case when t.id is null then r.auctioneerName else t.name end as displayName,
                   case when t.id is null then 'AUCTIONEER' else 'PARTICIPANT' end as role,
                   coalesce(t.googleSubject, r.auctioneerGoogleSubject) as subject
            from RoomStateEntity s join s.room r left join r.teams t on t.googleSubject = :subject
            where r.auctioneerGoogleSubject = :subject or t.id is not null
            order by r.createdAt desc
            """)
    List<Membership> findAccountRooms(String subject);

    interface Subscription {
        String getRoomCode();
        String getAuctioneerEmail();
        String getTeamEmail();
    }

    @Query("""
            select r.roomCode as roomCode, r.auctioneerEmail as auctioneerEmail, t.leaderboardEmail as teamEmail
            from RoomStateEntity s join s.room r left join r.teams t
            where s.auctionStatus = 'ENDED'
              and (r.auctioneerEmail is not null or t.leaderboardEmail is not null)
            """)
    List<Subscription> findLeaderboardSubscriptions();
}

