package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.persistence.entity.RoomEntity;
import com.ipl.backend_ipl_auction.persistence.entity.TeamEntity;
import com.ipl.backend_ipl_auction.persistence.repository.IplFixtureRepository;
import com.ipl.backend_ipl_auction.persistence.repository.RoomRepository;
import com.ipl.backend_ipl_auction.persistence.repository.TradeWindowNoticeRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.mail.MailProperties;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "spring.jpa.hibernate.ddl-auto=create-drop"
})
class TradeWindowEmailTests {
    @Autowired TradeWindowNoticeRepository notices;
    @Autowired RoomRepository rooms;
    @Autowired IplFixtureRepository fixtures;

    @Test
    void notifiesEachParticipantPrivatelyAtEachOpeningAndSkipsCompletedDeliveries() {
        var room = new RoomEntity();
        room.setRoomCode("abcd");
        room.setAuctioneerEmail("host@example.invalid");
        room.setTradeSetupPending(true);
        for (var name : List.of("bunty", "shunis")) {
            var team = new TeamEntity();
            team.setRoom(room);
            team.setName(name);
            if (name.equals("bunty")) team.setGoogleEmail("bunty@example.invalid");
            else team.setLeaderboardEmail("shunis@example.invalid");
            room.getTeams().add(team);
        }
        rooms.saveAndFlush(room);
        var clock = mock(Clock.class);
        var windows = new TradeWindows(fixtures, rooms, notices, 2027, clock);
        var smtp = new MailProperties();
        smtp.setUsername("sender@example.invalid");
        smtp.setPassword("test");
        var mail = mock(JavaMailSender.class);
        var sender = new TradeWindowEmail(notices, windows, mail, smtp, "https://auction.example");
        var first = LocalDateTime.parse("2027-01-01T17:00");
        var opening = Instant.parse("2027-01-01T11:30:00Z");
        when(clock.instant()).thenReturn(opening.minusSeconds(10));
        windows.configure("abcd", new TradeWindows.Schedule(first, first.plusHours(1), null, null), windows.now());
        sender.sendDue();
        verifyNoInteractions(mail);
        when(clock.instant()).thenReturn(opening);
        sender.sendDue();
        windows.configure("abcd", new TradeWindows.Schedule(null, null, first.plusDays(1),
                first.plusDays(1).plusHours(2)), windows.now());
        sender.sendDue();
        var messages = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail, times(2)).send(messages.capture());
        assertThat(messages.getAllValues()).extracting(m -> m.getTo()[0])
                .containsExactlyInAnyOrder("bunty@example.invalid", "shunis@example.invalid");
        for (var message : messages.getAllValues()) {
            assertThat(message.getTo()).hasSize(1);
            assertThat(message.getText()).contains("1 January 2027 at 6:00 PM IST", "/team-management/abcd?view=trades");
        }
        when(clock.instant()).thenReturn(opening.plusSeconds(86400));
        sender.sendDue();
        new TradeWindowEmail(notices, windows, mail, smtp, "https://auction.example").sendDue();
        verify(mail, times(4)).send(any(SimpleMailMessage.class));
        windows.configure("abcd", new TradeWindows.Schedule(List.of(
                new TradeWindows.Dates(first.plusDays(2), first.plusDays(2).plusHours(1)))), windows.now());
        sender.sendDue();
        verify(mail, times(4)).send(any(SimpleMailMessage.class));
        when(clock.instant()).thenReturn(opening.plusSeconds(2 * 86400));
        sender.sendDue();
        sender.sendDue();
        verify(mail, times(6)).send(any(SimpleMailMessage.class));
    }
}
