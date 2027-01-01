package com.ipl.backend_ipl_auction.fantasy;

import jakarta.mail.internet.InternetAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.mail.MailProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.event.EventListener;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Locale;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Component
@EnableConfigurationProperties(LeaderboardEmail.Options.class)
public class LeaderboardEmail {
    @ConfigurationProperties("fantasy.email")
    record Options(boolean enabled, boolean sendSample, String recipient, String room,
                   Map<String, String> playerIds) {}

    private static final Logger log = LoggerFactory.getLogger(LeaderboardEmail.class);
    private final Options options;
    private final LeaderboardService leaderboard;
    private final JavaMailSender mail;
    private final MailProperties smtp;
    private final Path directory;

    LeaderboardEmail(Options options, LeaderboardService leaderboard, JavaMailSender mail,
                     MailProperties smtp, MatchSyncScheduler.Settings settings) {
        this.options = options;
        this.leaderboard = leaderboard;
        this.mail = mail;
        this.smtp = smtp;
        this.directory = settings.outputDir();
    }

    @EventListener
    public void onReport(MatchSyncScheduler.Report report) {
        if (!report.sample() && !report.ended()) return;
        try {
            if (report.sample()) {
                // Local sample runs can repeat every 15 seconds. Only the configured tester receives them.
                publish(report, options.room(), options.recipient().isBlank() ? List.of() : List.of(options.recipient()));
                return;
            }
            leaderboard.subscribers().forEach((room, addresses) -> {
                if (options.room().isBlank() || options.room().equalsIgnoreCase(room)) {
                    publish(report, room, addresses);
                }
            });
        } catch (Exception failure) {
            log.error("Could not load leaderboard recipients for {} ({})", report.matchId(), failure.getClass().getSimpleName());
        }
    }

    private void publish(MatchSyncScheduler.Report report, String roomCode, Collection<String> recipients) {
        try {
            String room = roomCode.isBlank() ? "demo" : roomCode;
            if (!room.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException("Invalid room code");
            String stem = "leaderboard-" + room + "-" + report.matchId() + (report.sample() ? "-sample" : "");
            var entries = leaderboard.rank(report, roomCode, options.playerIds() == null ? Map.of() : options.playerIds());
            if (entries.isEmpty()) return;
            String title = (report.sample() ? "[SAMPLE] " : "") + report.league() + " Fantasy | " + room + " | Match leaderboard";
            String html = render(title, report.name(), entries);
            Files.writeString(directory.resolve(stem + ".html"), html);
            if (!options.enabled() || (report.sample() && !options.sendSample()) || recipients.isEmpty()) return;
            if (smtp.getUsername() == null || smtp.getUsername().isBlank()
                    || smtp.getPassword() == null || smtp.getPassword().isBlank()) {
                log.warn("Leaderboard email needs SMTP credentials");
                return;
            }
            for (String recipient : recipients) {
                try {
                    String marker = stem;
                    if (!report.sample()) {
                        byte[] bytes = recipient.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
                        marker += "-" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                    }
                    deliver(marker, recipient, title, html);
                } catch (Exception failure) {
                    log.error("Leaderboard delivery failed for {} ({}). Check SMTP and pending markers.",
                            stem, failure.getClass().getSimpleName());
                }
            }
        } catch (LeaderboardService.DifferentLeague ignored) {
            // This match belongs to the other league.
        } catch (Exception failure) {
            log.error("Leaderboard failed for {} ({}). Check room and mappings.",
                    report.matchId(), failure.getClass().getSimpleName());
        }
    }

    private void deliver(String marker, String recipient, String title, String html) throws Exception {
        Path sent = directory.resolve(marker + ".sent");
        Path pending = directory.resolve(marker + ".pending");
        if (Files.exists(sent) || Files.exists(pending)) return;
        var message = mail.createMimeMessage();
        var helper = new MimeMessageHelper(message, "UTF-8");
        helper.setFrom(new InternetAddress(smtp.getUsername(), true));
        helper.setTo(new InternetAddress(recipient, true));
        helper.setSubject(title);
        helper.setText(html, true);
        // Claim each delivery separately. Never expose other room members' addresses.
        try {
            Files.createFile(pending);
        } catch (FileAlreadyExistsException alreadyClaimed) {
            return;
        }
        if (Files.exists(sent)) {
            Files.deleteIfExists(pending);
            return;
        }
        mail.send(message);
        Files.move(pending, sent);
        log.info("SMTP accepted a match leaderboard");
    }

    static String render(String title, String match, List<LeaderboardService.Entry> entries) {
        var html = new StringBuilder("<!doctype html><html><head><meta charset='utf-8'></head>")
                .append("<body style='font:16px Arial;color:#153450'><h2>").append(HtmlUtils.htmlEscape(title))
                .append("</h2><p>").append(HtmlUtils.htmlEscape(match))
                .append("</p><table cellpadding='10' cellspacing='0' style='width:100%;max-width:540px'>")
                .append("<tr style='background:#153450;color:white' align='left'><th>Rank</th><th>Team</th><th>Points</th></tr>");
        for (var entry : entries) {
            int rank = entry.rank();
            html.append("<tr style='background:").append(rank == 1 ? "#fff1bd" : "#eef5fa")
                    .append("'><td>").append(rank).append("</td><td>").append(HtmlUtils.htmlEscape(entry.teamName()))
                    .append("</td><td>").append(BigDecimal.valueOf(entry.points()).stripTrailingZeros().toPlainString()).append("</td></tr>");
        }
        return html.append("</table></body></html>").toString();
    }
}
