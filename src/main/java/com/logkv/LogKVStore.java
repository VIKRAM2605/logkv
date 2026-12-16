package com.logkv;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public class LogKVStore implements AutoCloseable {

    private final Path dataFile;
    private final RandomAccessFile raf;
    private final Map<String, Long> index;
    private boolean closed;

    public LogKVStore(Path dataFile) throws IOException {
        if (dataFile == null) {
            throw new IllegalArgumentException("Data file path must not be null");
        }
        this.dataFile = dataFile;
        Path parent = dataFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        this.raf = new RandomAccessFile(dataFile.toFile(), "rw");
        this.index = new HashMap<>();
        this.closed = false;
        recoverAndBuildIndex();
    }

    private void recoverAndBuildIndex() throws IOException {
        long fileLength = raf.length();
        long offset = 0;

        while (offset < fileLength) {
            Optional<LogRecord> maybeRecord = LogRecord.readAt(raf, offset, fileLength);
            if (maybeRecord.isEmpty()) {
                raf.setLength(offset);
                raf.getChannel().force(true);
                break;
            }
            LogRecord record = maybeRecord.get();
            if (record.type() == LogRecord.TYPE_PUT) {
                index.put(record.key(), offset);
            } else if (record.type() == LogRecord.TYPE_DELETE) {
                index.remove(record.key());
            }
            offset += record.totalBytes();
        }
    }

    public synchronized void put(String key, String value) throws IOException {
        validateKey(key);
        if (value == null) {
            throw new IllegalArgumentException("Value must not be null");
        }
        ensureOpen();
        byte[] encoded = LogRecord.encodePut(key, value);
        long offset = appendRecord(encoded);
        index.put(key, offset);
    }

    public synchronized Optional<String> get(String key) throws IOException {
        validateKey(key);
        ensureOpen();
        Long offset = index.get(key);
        if (offset == null) {
            return Optional.empty();
        }
        Optional<LogRecord> maybeRecord = LogRecord.readAt(raf, offset, raf.length());
        if (maybeRecord.isEmpty()) {
            throw new IOException("Corrupt record at offset " + offset + " for key: " + key);
        }
        LogRecord record = maybeRecord.get();
        if (record.type() != LogRecord.TYPE_PUT || !record.key().equals(key)) {
            throw new IOException("Unexpected record at offset " + offset + " for key: " + key);
        }
        return Optional.of(record.value());
    }

    public synchronized boolean delete(String key) throws IOException {
        validateKey(key);
        ensureOpen();
        if (!index.containsKey(key)) {
            return false;
        }
        byte[] encoded = LogRecord.encodeDelete(key);
        appendRecord(encoded);
        index.remove(key);
        return true;
    }

    public synchronized int size() {
        ensureOpen();
        return index.size();
    }

    public synchronized long fileSize() throws IOException {
        ensureOpen();
        return raf.length();
    }

    public Path getDataFile() {
        return dataFile;
    }

    private long appendRecord(byte[] recordBytes) throws IOException {
        long offset = raf.length();
        raf.seek(offset);
        raf.write(recordBytes);
        raf.getChannel().force(true);
        return offset;
    }

    private void validateKey(String key) {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("Key must not be null or empty");
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Store is closed");
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            raf.close();
        }
    }
}

