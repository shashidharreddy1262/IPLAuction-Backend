package com.ipl.backend_ipl_auction.auction.service;

import com.ipl.backend_ipl_auction.persistence.repository.TradeWindowNoticeRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.mail.MailProperties;
import org.springframework.data.domain.PageRequest;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

@Slf4j
@Component
@ConditionalOnProperty(name = "auction.trading-email.enabled", havingValue = "true")
public class TradeWindowEmail {
    private static final DateTimeFormatter DEADLINE = DateTimeFormatter
            .ofPattern("d MMMM uuuu 'at' h:mm a 'IST'", Locale.ENGLISH).withZone(ZoneId.of("Asia/Kolkata"));
    private final TradeWindowNoticeRepository notices;
    private final TradeWindows windows;
    private final JavaMailSender mail;
    private final MailProperties smtp;
    private final String frontend;

    public TradeWindowEmail(TradeWindowNoticeRepository notices, TradeWindows windows, JavaMailSender mail,
                            MailProperties smtp, @Value("${auction.frontend-origin:http://localhost:5173}") String frontend) {
        this.notices = notices;
        this.windows = windows;
        this.mail = mail;
        this.smtp = smtp;
        this.frontend = frontend.replaceAll("/+$", "");
    }

    @Scheduled(fixedDelay = 15000)
    public void sendDue() {
        if (smtp.getUsername() == null || smtp.getUsername().isBlank()
                || smtp.getPassword() == null || smtp.getPassword().isBlank()) return;
        for (var delivery : notices.due(windows.now(), PageRequest.of(0, 50))) {
            var now = windows.now();
            if (notices.claim(delivery.getId(), now, now.plusSeconds(300)) == 0) continue;
            try {
                var room = delivery.getRoomCode();
                var message = new SimpleMailMessage();
                message.setFrom(smtp.getUsername());
                message.setTo(delivery.getAddress());
                message.setSubject("Trading is open | Room " + room.toUpperCase(Locale.ROOT));
                message.setText("""
                        The trading window has opened for room %s.

                        Trading closes on %s. Both owners must agree before closing.

                        Open Team management → Trading window to propose or review a trade.
                        %s/team-management/%s?view=trades
                        """.formatted(room.toUpperCase(Locale.ROOT), DEADLINE.format(delivery.getClosesAt()), frontend, room));
                mail.send(message);
                notices.delivered(delivery.getId(), windows.now());
            } catch (RuntimeException failure) {
                log.warn("Trading notice {} failed ({}). Will retry while the window is open.",
                        delivery.getId(), failure.getClass().getSimpleName());
            }
        }
    }
}
