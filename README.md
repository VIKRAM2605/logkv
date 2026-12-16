# LogKV

A simple, persistent key-value store written in Java 17 using an append-only log file, CRC32 checksums, an in-memory hash index, crash recovery, a TCP server, and a CLI.

## Features

- `put`, `get`, and `delete` operations (deletes append tombstone records)
- Append-only log file (`RandomAccessFile` + `FileChannel.force(true)` on writes)
- Per-record CRC32 checksum protecting header metadata and key/value payload
- In-memory `HashMap<String, Long>` mapping each live key to its byte offset in the log
- Startup index rebuild and crash recovery that truncates a partial or corrupt tail record
- Line-based TCP server accepting `PUT`, `GET`, `DELETE`, `PING`, and `QUIT`
- Picocli-based CLI (`put`, `get`, `delete`, `ping` subcommands plus interactive REPL) supporting both TCP server mode and local `--file` mode

## Binary Record Format

Each record appended to the log file has a fixed 13-byte header followed by the UTF-8 key and value bytes:

```text
+------------+------------+------------+--------------+-----------+-------------+
| crc32 (4B) | type (1B)  | keyLen (4B)| valLen (4B)  | key bytes | value bytes |
+------------+------------+------------+--------------+-----------+-------------+
|<--- checked by crc32 -------------------------------------------------------->|
```

- `crc32`: 32-bit CRC computed over `type`, `keyLen`, `valLen`, `key bytes`, and `value bytes`
- `type`: `1` = `PUT`, `2` = `DELETE` (tombstone, with `valLen = 0`)
- `keyLen` / `valLen`: big-endian 32-bit integers

## Crash Recovery

On startup, `LogKVStore` scans the log file sequentially from offset `0`:

1. Reads and validates the 13-byte header and checks that the payload fits within the remaining file bytes.
2. Reads the key and value bytes and verifies the CRC32 checksum.
3. Updates the in-memory hash index (`put` inserts or updates the offset; `delete` removes the key).
4. If the tail contains an incomplete header, truncated payload, invalid header fields, or CRC mismatch, the file is truncated at the start offset of that record so future appends continue cleanly.

## Project Files

- `pom.xml` — Maven build configuration (Java 17, Picocli, JUnit 5, shaded runnable JAR)
- `src/main/java/com/logkv/LogRecord.java` — Binary record encoding, decoding, and CRC32 verification
- `src/main/java/com/logkv/LogKVStore.java` — Append-only storage engine, in-memory offset index, and tail-truncation recovery
- `src/main/java/com/logkv/LogKVServer.java` — Multi-client TCP server and text command handler
- `src/main/java/com/logkv/LogKVCli.java` — Picocli CLI client (`put`, `get`, `delete`, `ping`, and REPL)
- `src/main/java/com/logkv/Main.java` — Picocli root command dispatching `server` and `cli` subcommands
- `src/test/java/com/logkv/LogKVStoreTest.java` — JUnit tests for CRUD, restarts, and partial/corrupt tail recovery
- `src/test/java/com/logkv/LogKVServerTest.java` — JUnit tests for TCP commands, restarts, concurrency, and CLI

## Build & Run Steps

### Prerequisites

- Java 17 or newer
- Maven 3.8+

### Run Tests

```bash
mvn test
```

### Run with Maven (`exec:java`)

You can run the server or CLI directly with Maven without building the JAR first:

```bash
mvn -q compile exec:java
mvn -q compile exec:java -Dexec.args="server --port 7070 --file logkv.data"
mvn -q compile exec:java -Dexec.args="cli --file logkv.data"
mvn -q compile exec:java -Dexec.args="cli --file logkv.data put name Alice"
mvn -q compile exec:java -Dexec.args="cli --file logkv.data get name"
```

On Windows PowerShell, quote the entire `-Dexec.args` property:

```powershell
mvn -q compile exec:java "-Dexec.args=cli --file logkv.data"
```

### Build Runnable JAR

```bash
mvn package
```

This creates `target/logkv-0.1.0.jar`.

### Start the TCP Server

Default port is `7070` and default data file is `logkv.data`:

```bash
java -jar target/logkv-0.1.0.jar server --port 7070 --file logkv.data
```

### Use the CLI (Picocli)

Show help and available subcommands:

```bash
java -jar target/logkv-0.1.0.jar --help
java -jar target/logkv-0.1.0.jar cli --help
```

Interactive REPL connected to the server:

```bash
java -jar target/logkv-0.1.0.jar cli --host localhost --port 7070
```

One-shot subcommands against the server (`put`, `get`, `delete`, `ping`):

```bash
java -jar target/logkv-0.1.0.jar cli put name Alice
java -jar target/logkv-0.1.0.jar cli get name
java -jar target/logkv-0.1.0.jar cli delete name
java -jar target/logkv-0.1.0.jar cli ping
```

Direct local file mode (without starting a TCP server):

```bash
java -jar target/logkv-0.1.0.jar cli --file logkv.data
java -jar target/logkv-0.1.0.jar cli --file logkv.data put name Alice
java -jar target/logkv-0.1.0.jar cli --file logkv.data get name
```

### TCP Protocol Example

You can also connect with any raw TCP client (such as `nc` or `telnet`):

```text
PUT greeting hello world
OK
GET greeting
VALUE hello world
DELETE greeting
OK
GET greeting
NOT_FOUND
PING
PONG
QUIT
BYE
```

## Planned Features (Not Implemented Yet)

- **Compaction**: Rewriting the log file to discard overwritten values and tombstones so disk usage stays bounded.
- **Replication**: Streaming log records to follower nodes for fault tolerance and read scaling.

