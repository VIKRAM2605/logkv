package com.logkv;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.zip.CRC32;

public record LogRecord(byte type, String key, String value, long totalBytes) {

    public static final byte TYPE_PUT = 1;
    public static final byte TYPE_DELETE = 2;
    public static final int HEADER_SIZE = 13;

    public static byte[] encodePut(String key, String value) {
        return encode(TYPE_PUT, key, value);
    }

    public static byte[] encodeDelete(String key) {
        return encode(TYPE_DELETE, key, "");
    }

    private static byte[] encode(byte type, String key, String value) {
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        byte[] valBytes = type == TYPE_DELETE ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
        long totalSize = (long) HEADER_SIZE + keyBytes.length + valBytes.length;
        if (totalSize > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Record size exceeds maximum supported length");
        }

        byte[] recordBytes = new byte[(int) totalSize];
        ByteBuffer buffer = ByteBuffer.wrap(recordBytes);
        buffer.position(4);
        buffer.put(type);
        buffer.putInt(keyBytes.length);
        buffer.putInt(valBytes.length);
        buffer.put(keyBytes);
        buffer.put(valBytes);

        int crc = computeCrc(type, keyBytes.length, valBytes.length, keyBytes, valBytes);
        buffer.putInt(0, crc);
        return recordBytes;
    }

    public static Optional<LogRecord> readAt(RandomAccessFile raf, long offset, long fileLength) throws IOException {
        if (offset < 0 || fileLength - offset < HEADER_SIZE) {
            return Optional.empty();
        }

        byte[] header = new byte[HEADER_SIZE];
        raf.seek(offset);
        raf.readFully(header);

        ByteBuffer buffer = ByteBuffer.wrap(header);
        int storedCrc = buffer.getInt();
        byte type = buffer.get();
        int keyLength = buffer.getInt();
        int valueLength = buffer.getInt();

        long remainingBytes = fileLength - offset - HEADER_SIZE;
        if (!isValidHeader(type, keyLength, valueLength, remainingBytes)) {
            return Optional.empty();
        }

        byte[] keyBytes = new byte[keyLength];
        byte[] valBytes = new byte[valueLength];
        raf.readFully(keyBytes);
        if (valueLength > 0) {
            raf.readFully(valBytes);
        }

        int actualCrc = computeCrc(type, keyLength, valueLength, keyBytes, valBytes);
        if (actualCrc != storedCrc) {
            return Optional.empty();
        }

        String key = new String(keyBytes, StandardCharsets.UTF_8);
        String value = type == TYPE_DELETE ? "" : new String(valBytes, StandardCharsets.UTF_8);
        long totalBytes = (long) HEADER_SIZE + keyLength + valueLength;
        return Optional.of(new LogRecord(type, key, value, totalBytes));
    }

    private static boolean isValidHeader(byte type, int keyLength, int valueLength, long remainingBytes) {
        if (type != TYPE_PUT && type != TYPE_DELETE) {
            return false;
        }
        if (keyLength <= 0 || valueLength < 0) {
            return false;
        }
        if (type == TYPE_DELETE && valueLength != 0) {
            return false;
        }
        return (long) keyLength + (long) valueLength <= remainingBytes;
    }

    public static int computeCrc(byte type, int keyLength, int valueLength, byte[] keyBytes, byte[] valBytes) {
        ByteBuffer headerTail = ByteBuffer.allocate(9);
        headerTail.put(type);
        headerTail.putInt(keyLength);
        headerTail.putInt(valueLength);

        CRC32 crc32 = new CRC32();
        crc32.update(headerTail.array());
        crc32.update(keyBytes);
        crc32.update(valBytes);
        return (int) crc32.getValue();
    }
}

