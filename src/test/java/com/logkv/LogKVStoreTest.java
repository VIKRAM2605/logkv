package com.logkv;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogKVStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void putGetOverwriteAndDelete() throws IOException {
        Path dbFile = tempDir.resolve("basic.kvlog");
        try (LogKVStore store = new LogKVStore(dbFile)) {
            assertEquals(Optional.empty(), store.get("missing"));

            store.put("user", "alice");
            store.put("empty", "");
            store.put("unicode", "こんにちは");

            assertEquals(Optional.of("alice"), store.get("user"));
            assertEquals(Optional.of(""), store.get("empty"));
            assertEquals(Optional.of("こんにちは"), store.get("unicode"));
            assertEquals(3, store.size());

            store.put("user", "bob");
            assertEquals(Optional.of("bob"), store.get("user"));
            assertEquals(3, store.size());

            long sizeBeforeDelete = store.fileSize();
            assertTrue(store.delete("user"));
            assertFalse(store.delete("user"));
            assertEquals(Optional.empty(), store.get("user"));
            assertEquals(2, store.size());
            assertTrue(store.fileSize() > sizeBeforeDelete);
        }
    }

    @Test
    void validatesNullOrEmptyKeysAndNullValues() throws IOException {
        Path dbFile = tempDir.resolve("validate.kvlog");
        try (LogKVStore store = new LogKVStore(dbFile)) {
            assertThrows(IllegalArgumentException.class, () -> store.put(null, "v"));
            assertThrows(IllegalArgumentException.class, () -> store.put("", "v"));
            assertThrows(IllegalArgumentException.class, () -> store.put("k", null));
            assertThrows(IllegalArgumentException.class, () -> store.get(null));
            assertThrows(IllegalArgumentException.class, () -> store.get(""));
            assertThrows(IllegalArgumentException.class, () -> store.delete(null));
        }
    }

    @Test
    void restartRebuildsIndexAndRespectsTombstones() throws IOException {
        Path dbFile = tempDir.resolve("restart.kvlog");
        try (LogKVStore store = new LogKVStore(dbFile)) {
            store.put("k1", "v1");
            store.put("k2", "v2");
            store.put("k1", "v1-updated");
            assertTrue(store.delete("k2"));
            store.put("k3", "v3");
        }

        try (LogKVStore reopened = new LogKVStore(dbFile)) {
            assertEquals(2, reopened.size());
            assertEquals(Optional.of("v1-updated"), reopened.get("k1"));
            assertEquals(Optional.empty(), reopened.get("k2"));
            assertEquals(Optional.of("v3"), reopened.get("k3"));

            reopened.put("k2", "v2-reborn");
            assertEquals(Optional.of("v2-reborn"), reopened.get("k2"));
        }

        try (LogKVStore reopenedAgain = new LogKVStore(dbFile)) {
            assertEquals(3, reopenedAgain.size());
            assertEquals(Optional.of("v2-reborn"), reopenedAgain.get("k2"));
        }
    }

    @Test
    void recoveryTruncatesPartialHeaderTail() throws IOException {
        Path dbFile = tempDir.resolve("partial-header.kvlog");
        long validLength;
        try (LogKVStore store = new LogKVStore(dbFile)) {
            store.put("a", "alpha");
            store.put("b", "beta");
            validLength = store.fileSize();
        }

        try (RandomAccessFile raf = new RandomAccessFile(dbFile.toFile(), "rw")) {
            raf.seek(validLength);
            raf.write(new byte[]{1, 2, 3, 4, 5});
        }

        try (LogKVStore recovered = new LogKVStore(dbFile)) {
            assertEquals(validLength, recovered.fileSize());
            assertEquals(2, recovered.size());
            assertEquals(Optional.of("alpha"), recovered.get("a"));
            assertEquals(Optional.of("beta"), recovered.get("b"));

            recovered.put("c", "gamma");
        }

        try (LogKVStore reopened = new LogKVStore(dbFile)) {
            assertEquals(3, reopened.size());
            assertEquals(Optional.of("gamma"), reopened.get("c"));
        }
    }

    @Test
    void recoveryTruncatesPartialPayloadTail() throws IOException {
        Path dbFile = tempDir.resolve("partial-payload.kvlog");
        long validLength;
        try (LogKVStore store = new LogKVStore(dbFile)) {
            store.put("k1", "one");
            validLength = store.fileSize();
        }

        byte[] fullRecord = LogRecord.encodePut("k2", "a-much-longer-value");
        try (RandomAccessFile raf = new RandomAccessFile(dbFile.toFile(), "rw")) {
            raf.seek(validLength);
            raf.write(fullRecord, 0, fullRecord.length - 5);
        }

        try (LogKVStore recovered = new LogKVStore(dbFile)) {
            assertEquals(validLength, recovered.fileSize());
            assertEquals(1, recovered.size());
            assertEquals(Optional.of("one"), recovered.get("k1"));
            assertEquals(Optional.empty(), recovered.get("k2"));
        }
    }

    @Test
    void recoveryTruncatesCorruptCrcTailRecord() throws IOException {
        Path dbFile = tempDir.resolve("corrupt-crc.kvlog");
        long lengthAfterFirst;
        try (LogKVStore store = new LogKVStore(dbFile)) {
            store.put("first", "value-1");
            lengthAfterFirst = store.fileSize();
            store.put("second", "value-2");
        }

        try (RandomAccessFile raf = new RandomAccessFile(dbFile.toFile(), "rw")) {
            long lastBytePos = raf.length() - 1;
            raf.seek(lastBytePos);
            byte original = raf.readByte();
            raf.seek(lastBytePos);
            raf.writeByte(original ^ 0xFF);
        }

        try (LogKVStore recovered = new LogKVStore(dbFile)) {
            assertEquals(lengthAfterFirst, recovered.fileSize());
            assertEquals(1, recovered.size());
            assertEquals(Optional.of("value-1"), recovered.get("first"));
            assertEquals(Optional.empty(), recovered.get("second"));

            recovered.put("third", "value-3");
        }

        try (LogKVStore reopened = new LogKVStore(dbFile)) {
            assertEquals(2, reopened.size());
            assertEquals(Optional.of("value-1"), reopened.get("first"));
            assertEquals(Optional.of("value-3"), reopened.get("third"));
        }
    }

    @Test
    void recoveryTruncatesCorruptTombstoneTail() throws IOException {
        Path dbFile = tempDir.resolve("corrupt-tombstone.kvlog");
        long lengthBeforeDelete;
        try (LogKVStore store = new LogKVStore(dbFile)) {
            store.put("item", "kept");
            lengthBeforeDelete = store.fileSize();
            assertTrue(store.delete("item"));
        }

        try (RandomAccessFile raf = new RandomAccessFile(dbFile.toFile(), "rw")) {
            long lastBytePos = raf.length() - 1;
            raf.seek(lastBytePos);
            byte original = raf.readByte();
            raf.seek(lastBytePos);
            raf.writeByte(original ^ 0x0F);
        }

        try (LogKVStore recovered = new LogKVStore(dbFile)) {
            assertEquals(lengthBeforeDelete, recovered.fileSize());
            assertEquals(Optional.of("kept"), recovered.get("item"));
        }
    }

    @Test
    void recoveryHandlesCorruptOversizedLengthHeaderWithoutOom() throws IOException {
        Path dbFile = tempDir.resolve("corrupt-header.kvlog");
        long validLength;
        try (LogKVStore store = new LogKVStore(dbFile)) {
            store.put("safe", "ok");
            validLength = store.fileSize();
        }

        ByteBuffer badHeader = ByteBuffer.allocate(LogRecord.HEADER_SIZE);
        badHeader.putInt(123456);
        badHeader.put(LogRecord.TYPE_PUT);
        badHeader.putInt(Integer.MAX_VALUE);
        badHeader.putInt(100);

        try (RandomAccessFile raf = new RandomAccessFile(dbFile.toFile(), "rw")) {
            raf.seek(validLength);
            raf.write(badHeader.array());
        }

        try (LogKVStore recovered = new LogKVStore(dbFile)) {
            assertEquals(validLength, recovered.fileSize());
            assertEquals(Optional.of("ok"), recovered.get("safe"));
        }
    }
}

