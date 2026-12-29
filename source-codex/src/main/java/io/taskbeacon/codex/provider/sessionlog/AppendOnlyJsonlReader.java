package io.taskbeacon.codex.provider.sessionlog;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.util.*;
import java.util.function.Function;

public final class AppendOnlyJsonlReader {
    private final long maxReadBytes;
    private final long initialTailBytes;
    private final Clock clock;
    private final Map<Path, FileCursor> cursors = new HashMap<>();
    /** Where the first complete line of the initial tail read begins; everything before it was skipped. */
    private final Map<Path, Long> tailStarts = new HashMap<>();

    public AppendOnlyJsonlReader(long maxReadBytes, long initialTailBytes, Clock clock) {
        if (maxReadBytes <= 0 || initialTailBytes <= 0) throw new IllegalArgumentException("read limits must be positive");
        this.maxReadBytes = maxReadBytes;
        this.initialTailBytes = initialTailBytes;
        this.clock = Objects.requireNonNull(clock);
    }

    public synchronized List<String> readAvailable(Path input) throws IOException {
        Path path = input.toAbsolutePath().normalize();
        BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
        Object identity = attrs.fileKey() == null ? path : attrs.fileKey();
        FileCursor cursor = cursors.get(path);
        boolean replaced = cursor != null && !Objects.equals(cursor.fileIdentity(), identity);
        boolean truncated = cursor != null && attrs.size() < cursor.offset();
        long offset;
        byte[] partial;
        if (cursor == null || replaced || truncated) {
            offset = Math.max(0, attrs.size() - initialTailBytes);
            partial = new byte[0];
        } else {
            offset = cursor.offset();
            partial = cursor.partialLine();
        }
        if (offset >= attrs.size()) {
            cursors.put(path, new FileCursor(path, offset, identity, partial, clock.instant()));
            return List.of();
        }
        int count = (int) Math.min(maxReadBytes, attrs.size() - offset);
        byte[] bytes = new byte[count];
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            file.seek(offset);
            file.readFully(bytes);
        }
        if ((cursor == null || replaced || truncated) && offset > 0) {
            int newline = indexOf(bytes, (byte) '\n', 0);
            if (newline < 0) {
                tailStarts.put(path, offset + count);
                cursors.put(path, new FileCursor(path, offset + count, identity, new byte[0], clock.instant()));
                return List.of();
            }
            tailStarts.put(path, offset + newline + 1);
            bytes = Arrays.copyOfRange(bytes, newline + 1, bytes.length);
        }
        byte[] combined = new byte[partial.length + bytes.length];
        System.arraycopy(partial, 0, combined, 0, partial.length);
        System.arraycopy(bytes, 0, combined, partial.length, bytes.length);
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int index = 0; index < combined.length; index++) {
            if (combined[index] == '\n') {
                int end = index > start && combined[index - 1] == '\r' ? index - 1 : index;
                if (end > start) lines.add(new String(combined, start, end - start, StandardCharsets.UTF_8));
                start = index + 1;
            }
        }
        byte[] remainder = Arrays.copyOfRange(combined, start, combined.length);
        cursors.put(path, new FileCursor(path, offset + count, identity, remainder, clock.instant()));
        return List.copyOf(lines);
    }

    public synchronized FileCursor cursor(Path path) { return cursors.get(path.toAbsolutePath().normalize()); }

    /**
     * Searches the part of the file that the initial tail read skipped, from the newest line to the oldest, and
     * returns the first match. Used when TaskBeacon starts in the middle of a turn longer than the tail.
     */
    public synchronized <T> Optional<T> findBeforeTail(Path input, Function<String, Optional<T>> match)
            throws IOException {
        Path path = input.toAbsolutePath().normalize();
        long position = tailStarts.getOrDefault(path, 0L);
        byte[] carry = new byte[0]; // the end of a line whose beginning lies in an earlier block
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            while (position > 0) {
                int count = (int) Math.min(maxReadBytes, position);
                position -= count;
                byte[] block = new byte[count + carry.length];
                file.seek(position);
                file.readFully(block, 0, count);
                System.arraycopy(carry, 0, block, count, carry.length);
                int lineEnd = block.length;
                for (int index = count - 1; index >= 0; index--) {
                    if (block[index] != '\n') continue;
                    Optional<T> found = matchLine(block, index + 1, lineEnd, match);
                    if (found.isPresent()) return found;
                    lineEnd = index;
                }
                if (position == 0) return matchLine(block, 0, lineEnd, match);
                carry = Arrays.copyOfRange(block, 0, lineEnd);
            }
        }
        return Optional.empty();
    }

    private static <T> Optional<T> matchLine(byte[] bytes, int start, int end, Function<String, Optional<T>> match) {
        if (end > start && bytes[end - 1] == '\r') end--;
        return end > start ? match.apply(new String(bytes, start, end - start, StandardCharsets.UTF_8))
                : Optional.empty();
    }
    public synchronized void forget(Path path) { cursors.remove(path.toAbsolutePath().normalize()); }
    private static int indexOf(byte[] bytes, byte value, int start) {
        for (int i = start; i < bytes.length; i++) if (bytes[i] == value) return i;
        return -1;
    }
}
