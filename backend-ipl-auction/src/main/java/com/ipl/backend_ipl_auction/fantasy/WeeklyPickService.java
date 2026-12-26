package com.ipl.backend_ipl_auction.fantasy;

import com.ipl.backend_ipl_auction.auction.model.AuctionStatus;
import com.ipl.backend_ipl_auction.auction.model.Player;
import com.ipl.backend_ipl_auction.auction.service.AuctionRoomService;
import com.ipl.backend_ipl_auction.persistence.entity.WeeklyPickEntity;
import com.ipl.backend_ipl_auction.persistence.repository.WeeklyPickRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

@Service
@RequiredArgsConstructor
public class WeeklyPickService {
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private final AuctionRoomService rooms;
    private final WeeklyPickRepository picks;

    public record Selection(String weekStart, String captainId, String viceCaptainId) {}
    public record Schedule(String currentWeek, List<Selection> selections) {}

    static LocalDate weekOf(Instant instant) {
        return instant.atZone(INDIA).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    public Schedule schedule(String room, String session, Selection selection) {
        var state = rooms.requireRoom(room);
        state.getLock().lock();
        try {
            if (state.getAuctionStatus() != AuctionStatus.ENDED) {
                throw new IllegalStateException("Weekly picks open after the auction ends.");
            }
            Long team = state.getTeamSessions().entrySet().stream()
                    .filter(entry -> entry.getValue().equals(session)).map(Map.Entry::getKey).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Rejoin as a participant to choose captains."));
            Instant now = Instant.now();
            LocalDate currentWeek = weekOf(now);
            if (selection != null) {
                LocalDate start;
                try {
                    start = LocalDate.parse(Objects.toString(selection.weekStart(), ""));
                } catch (DateTimeParseException invalid) {
                    throw new IllegalArgumentException("Choose a valid week.");
                }
                if (start.getDayOfWeek() != DayOfWeek.MONDAY || start.isBefore(currentWeek) || start.getYear() > 9999) {
                    throw new IllegalArgumentException("Choose a Monday in the current or a future week.");
                }
                var ids = state.getTeams().get(team).getPlayers().stream().map(Player::getId).toList();
                if (!ids.contains(selection.captainId()) || !ids.contains(selection.viceCaptainId())
                        || selection.captainId().equals(selection.viceCaptainId())) {
                    throw new IllegalArgumentException("Choose two different players from your own squad.");
                }
                // Keep earlier selections so changing the pair cannot affect a match already underway.
                var pick = new WeeklyPickEntity();
                pick.setWeekStart(start);
                pick.setTeamId(team);
                pick.setCaptainId(selection.captainId());
                pick.setViceCaptainId(selection.viceCaptainId());
                pick.setEffectiveAt(now);
                picks.save(pick);
            }
            Map<LocalDate, Selection> latest = new TreeMap<>();
            for (var pick : picks.findByTeamIdOrderByIdDesc(team)) {
                if (!pick.getWeekStart().isBefore(currentWeek)) {
                    latest.putIfAbsent(pick.getWeekStart(), new Selection(pick.getWeekStart().toString(),
                            pick.getCaptainId(), pick.getViceCaptainId()));
                }
            }
            return new Schedule(currentWeek.toString(), List.copyOf(latest.values()));
        } finally {
            state.getLock().unlock();
        }
    }
}
