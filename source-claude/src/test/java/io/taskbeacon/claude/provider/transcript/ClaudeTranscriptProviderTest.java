package io.taskbeacon.claude.provider.transcript;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.taskbeacon.claude.ClaudeSourceConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.*;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class ClaudeTranscriptProviderTest {
    @TempDir Path projects;

    private static final class MutableClock extends Clock {
        private volatile Instant now;
        MutableClock(Instant now) { this.now = now; }
        void advance(Duration by) { now = now.plus(by); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static List<String> types(List<io.taskbeacon.claude.signal.ClaudeRawSignal> signals) {
        return signals.stream().map(io.taskbeacon.claude.signal.ClaudeRawSignal::signalType).toList();
    }

    @Test void openTurnStaysVisibleThroughLongSilentToolRunThenGoesQuietWithoutPretendingCompletion()
            throws Exception {
        Instant start = Instant.parse("2026-09-10T00:00:30Z");
        Path project = Files.createDirectory(projects.resolve("demo"));
        Path file = project.resolve("s1.jsonl");
        Files.writeString(file, """
                {"type":"user","sessionId":"s1","cwd":"C:/work","timestamp":"2026-09-10T00:00:00Z","message":{"content":"prompt"}}
                {"type":"assistant","sessionId":"s1","timestamp":"2026-09-10T00:00:10Z","message":{"content":[{"type":"tool_use","name":"Bash"}]}}
                """);
        Files.setLastModifiedTime(file, FileTime.from(start));
        MutableClock clock = new MutableClock(start);
        ClaudeSourceConfig config = new ClaudeSourceConfig(projects, 4096, 4096,
                Duration.ofMillis(10), Duration.ofHours(1), Duration.ofSeconds(15), Duration.ofMinutes(30));
        ClaudeTranscriptProvider provider = new ClaudeTranscriptProvider(config, clock, new ObjectMapper());
        List<io.taskbeacon.claude.signal.ClaudeRawSignal> signals = new java.util.ArrayList<>();
        try {
            provider.scanOnce(signals::add);
            clock.advance(Duration.ofMinutes(10)); // e.g. a long build or a large Write being generated
            provider.scanOnce(signals::add);
            assertFalse(types(signals).contains("session_quiet"));

            clock.advance(Duration.ofMinutes(25));
            provider.scanOnce(signals::add);
            assertEquals(List.of("user_prompt", "tool_started", "session_quiet"), types(signals));
        } finally {
            provider.close();
        }
    }

    @Test void localSlashCommandDoesNotOpenATurnSoTranscriptGoesQuietNormally() throws Exception {
        Instant now = Instant.parse("2026-09-10T00:01:00Z");
        Path project = Files.createDirectory(projects.resolve("local"));
        Path file = project.resolve("s3.jsonl");
        Files.writeString(file, """
                {"type":"user","sessionId":"s3","isMeta":true,"timestamp":"2026-09-10T00:00:00Z","message":{"content":"<local-command-caveat>caveat</local-command-caveat>"}}
                {"type":"user","sessionId":"s3","timestamp":"2026-09-10T00:00:00Z","message":{"content":"<command-name>/model</command-name>"}}
                {"type":"user","sessionId":"s3","timestamp":"2026-09-10T00:00:00Z","message":{"content":"<local-command-stdout>Set model</local-command-stdout>"}}
                {"type":"assistant","sessionId":"s3","timestamp":"2026-09-10T00:00:01Z","message":{"content":[{"type":"text","text":"x"}]}}
                """);
        Files.setLastModifiedTime(file, FileTime.from(now));
        ClaudeSourceConfig config = new ClaudeSourceConfig(projects, 4096, 4096,
                Duration.ofMillis(10), Duration.ofHours(1), Duration.ofSeconds(15), Duration.ofMinutes(30));
        ClaudeTranscriptProvider provider = new ClaudeTranscriptProvider(config,
                Clock.fixed(now, ZoneOffset.UTC), new ObjectMapper());
        List<io.taskbeacon.claude.signal.ClaudeRawSignal> signals = new java.util.ArrayList<>();
        try {
            provider.scanOnce(signals::add);
            assertEquals(List.of("assistant_message", "session_quiet"), types(signals));
        } finally {
            provider.close();
        }
    }

    @Test void quietSignalFromSubagentKeepsItsAgentId() throws Exception {
        Instant now = Instant.parse("2026-09-10T00:01:00Z");
        Path subagents = Files.createDirectories(projects.resolve("demo").resolve("s1").resolve("subagents"));
        Path file = subagents.resolve("agent-a7.jsonl");
        Files.writeString(file, """
                {"type":"assistant","sessionId":"s1","agentId":"a7","cwd":"C:/work","timestamp":"2026-09-10T00:00:00Z","message":{"content":[{"type":"thinking","thinking":"private"}]}}
                """);
        Files.setLastModifiedTime(file, FileTime.from(now));
        ClaudeSourceConfig config = new ClaudeSourceConfig(projects, 4096, 4096,
                Duration.ofMillis(10), Duration.ofHours(1), Duration.ofSeconds(15));
        ClaudeTranscriptProvider provider = new ClaudeTranscriptProvider(config,
                Clock.fixed(now, ZoneOffset.UTC), new ObjectMapper());
        List<io.taskbeacon.claude.signal.ClaudeRawSignal> signals = new CopyOnWriteArrayList<>();
        CountDownLatch quiet = new CountDownLatch(1);
        provider.start(signal -> {
            signals.add(signal);
            if (signal.signalType().equals("session_quiet")) quiet.countDown();
        });
        try {
            assertTrue(quiet.await(1, TimeUnit.SECONDS));
            var quietSignal = signals.stream().filter(signal -> signal.signalType().equals("session_quiet"))
                    .findFirst().orElseThrow();
            assertEquals("s1", quietSignal.sessionId());
            assertEquals("a7", quietSignal.agentId());
        } finally {
            provider.close();
        }
    }

    @Test void interruptionEndsTranscriptWithoutLaterQuietSignal() throws Exception {
        Instant now = Instant.parse("2026-09-10T00:01:00Z");
        Path project = Files.createDirectory(projects.resolve("cancelled"));
        Path file = project.resolve("s2.jsonl");
        Files.writeString(file, """
                {"type":"user","sessionId":"s2","timestamp":"2026-09-10T00:00:00Z","message":{"content":"prompt"}}
                {"type":"user","sessionId":"s2","timestamp":"2026-09-10T00:00:05Z","interruptedMessageId":"message-1","message":{"content":[{"type":"text","text":"interrupted"}]}}
                """);
        Files.setLastModifiedTime(file, FileTime.from(now));
        ClaudeSourceConfig config = new ClaudeSourceConfig(projects, 4096, 4096,
                Duration.ofMillis(10), Duration.ofHours(1), Duration.ofSeconds(15));
        ClaudeTranscriptProvider provider = new ClaudeTranscriptProvider(config,
                Clock.fixed(now, ZoneOffset.UTC), new ObjectMapper());
        List<io.taskbeacon.claude.signal.ClaudeRawSignal> signals = new java.util.ArrayList<>();
        try {
            provider.scanOnce(signals::add);
            provider.scanOnce(signals::add);
            assertEquals(List.of("user_prompt", "turn_cancelled"),
                    signals.stream().map(io.taskbeacon.claude.signal.ClaudeRawSignal::signalType).toList());
        } finally {
            provider.close();
        }
    }

    private static final String PROMPT = """
            {"type":"user","sessionId":"s9","cwd":"C:/work","timestamp":"2026-09-10T00:00:00Z","message":{"content":"go"}}
            """;
    private static final String TURN_END = """
            {"type":"system","subtype":"turn_duration","sessionId":"s9","timestamp":"2026-09-10T00:00:01Z"}
            """;

    /** Transcript whose end (much longer than the initial tail) holds only tool activity, plus a compaction. */
    private static String longActivity() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            text.append("{\"type\":\"assistant\",\"sessionId\":\"s9\",\"timestamp\":\"2026-09-10T00:%02d:%02dZ\","
                    .formatted(10 + i / 60, i % 60))
                    .append("\"message\":{\"content\":[{\"type\":\"thinking\",\"thinking\":\"\u601d\u8003\"}]}}\n");
            if (i == 190) text.append("{\"type\":\"user\",\"isCompactSummary\":true,\"sessionId\":\"s9\","
                    + "\"timestamp\":\"2026-09-10T00:13:10Z\",\"message\":{\"content\":\"summary\"}}\n");
        }
        return text.toString();
    }

    private List<io.taskbeacon.claude.signal.ClaudeRawSignal> firstScan(String content, int readBytes, int tailBytes)
            throws Exception {
        Instant now = Instant.parse("2026-09-10T00:13:30Z");
        Path file = Files.createDirectories(projects.resolve("long")).resolve("s9.jsonl");
        Files.writeString(file, content);
        Files.setLastModifiedTime(file, FileTime.from(now));
        ClaudeSourceConfig config = new ClaudeSourceConfig(projects, readBytes, tailBytes,
                Duration.ofMillis(10), Duration.ofHours(1), Duration.ofSeconds(15), Duration.ofMinutes(30));
        List<io.taskbeacon.claude.signal.ClaudeRawSignal> signals = new java.util.ArrayList<>();
        try (ClaudeTranscriptProvider provider = new ClaudeTranscriptProvider(config,
                Clock.fixed(now, ZoneOffset.UTC), new ObjectMapper())) {
            for (int i = 0; i < 40; i++) provider.scanOnce(signals::add);
        }
        return signals;
    }

    @Test void startingInTheMiddleOfALongTurnFindsItsPromptBeforeTheTail() throws Exception {
        for (int readBytes : new int[] {97, 512, 64 * 1024}) { // lines split across reads, and all in one read
            var signals = firstScan(TURN_END + PROMPT + longActivity(), readBytes, 2048);
            assertEquals("user_prompt", signals.getFirst().signalType(), "read size " + readBytes);
            assertEquals(Instant.parse("2026-09-10T00:00:00Z"), signals.getFirst().observedAt());
            assertEquals(1, types(signals).stream().filter("user_prompt"::equals).count());
            assertFalse(types(signals).contains("session_quiet"), "an open turn is not quiet after 15 seconds");
        }
    }

    @Test void activityAfterAFinishedTurnDoesNotReviveThatTurnsPrompt() throws Exception {
        assertFalse(types(firstScan(PROMPT + TURN_END + longActivity(), 512, 2048)).contains("user_prompt"));
    }
}
