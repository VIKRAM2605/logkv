package com.logkv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class LogKVServer implements AutoCloseable {

    public static final int DEFAULT_PORT = 7070;
    public static final String DEFAULT_DATA_FILE = "logkv.data";

    private final LogKVStore store;
    private final ServerSocket serverSocket;
    private final ExecutorService executor;
    private final Set<Socket> activeClients;
    private final CountDownLatch startedLatch;
    private volatile boolean running;

    public LogKVServer(int port, Path dataFile) throws IOException {
        this.store = new LogKVStore(dataFile);
        this.serverSocket = new ServerSocket(port);
        this.executor = Executors.newCachedThreadPool();
        this.activeClients = ConcurrentHashMap.newKeySet();
        this.startedLatch = new CountDownLatch(1);
        this.running = false;
    }

    public int getPort() {
        return serverSocket.getLocalPort();
    }

    public void start() {
        running = true;
        startedLatch.countDown();
        while (running) {
            try {
                Socket client = serverSocket.accept();
                activeClients.add(client);
                executor.submit(() -> handleClient(client));
            } catch (IOException e) {
                if (!running) {
                    break;
                }
                throw new UncheckedIOException(e);
            }
        }
    }

    public Thread startAsync() {
        Thread thread = new Thread(this::start, "logkv-server");
        thread.setDaemon(true);
        thread.start();
        try {
            startedLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return thread;
    }

    private void handleClient(Socket client) {
        try (client;
             BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8), true)) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String response = executeCommand(store, line);
                out.println(response);
                if ("BYE".equals(response) && isQuitCommand(line)) {
                    break;
                }
            }
        } catch (IOException ignored) {
        } finally {
            activeClients.remove(client);
        }
    }

    private static boolean isQuitCommand(String line) {
        String cmd = line.trim().toUpperCase(Locale.ROOT);
        return "QUIT".equals(cmd) || "EXIT".equals(cmd);
    }

    public static String executeCommand(LogKVStore store, String line) {
        if (line == null || line.isBlank()) {
            return "ERROR Empty command";
        }

        String trimmed = line.stripLeading();
        int firstSpace = findWhitespace(trimmed);
        String verb = (firstSpace == -1 ? trimmed : trimmed.substring(0, firstSpace)).toUpperCase(Locale.ROOT);
        String rest = firstSpace == -1 ? "" : trimmed.substring(firstSpace + 1);

        try {
            return switch (verb) {
                case "PUT" -> handlePut(store, rest);
                case "GET" -> handleGet(store, rest);
                case "DELETE" -> handleDelete(store, rest);
                case "PING" -> rest.isBlank() ? "PONG" : "ERROR Usage: PING";
                case "QUIT", "EXIT" -> rest.isBlank() ? "BYE" : "ERROR Usage: QUIT";
                default -> "ERROR Unknown command: " + verb;
            };
        } catch (IllegalArgumentException e) {
            return "ERROR " + e.getMessage();
        } catch (IOException e) {
            return "ERROR I/O failure: " + e.getMessage();
        }
    }

    private static String handlePut(LogKVStore store, String rest) throws IOException {
        String args = rest.stripLeading();
        int space = findWhitespace(args);
        if (space <= 0) {
            return "ERROR Usage: PUT <key> <value>";
        }
        String key = args.substring(0, space);
        String value = args.substring(space + 1);
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            return "ERROR Value must not contain newlines";
        }
        store.put(key, value);
        return "OK";
    }

    private static String handleGet(LogKVStore store, String rest) throws IOException {
        String key = rest.trim();
        if (key.isEmpty() || findWhitespace(key) != -1) {
            return "ERROR Usage: GET <key>";
        }
        Optional<String> value = store.get(key);
        return value.map(v -> "VALUE " + v).orElse("NOT_FOUND");
    }

    private static String handleDelete(LogKVStore store, String rest) throws IOException {
        String key = rest.trim();
        if (key.isEmpty() || findWhitespace(key) != -1) {
            return "ERROR Usage: DELETE <key>";
        }
        return store.delete(key) ? "OK" : "NOT_FOUND";
    }

    private static int findWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public void close() throws IOException {
        running = false;
        IOException firstError = null;
        try {
            serverSocket.close();
        } catch (IOException e) {
            firstError = e;
        }
        for (Socket client : activeClients) {
            try {
                client.close();
            } catch (IOException e) {
                if (firstError == null) {
                    firstError = e;
                }
            }
        }
        executor.shutdownNow();
        try {
            store.close();
        } catch (IOException e) {
            if (firstError == null) {
                firstError = e;
            }
        }
        if (firstError != null) {
            throw firstError;
        }
    }

    public static void main(String[] args) throws IOException {
        int port = DEFAULT_PORT;
        Path dataFile = Path.of(DEFAULT_DATA_FILE);

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port", "-p" -> {
                    if (i + 1 >= args.length) {
                        printUsage();
                        return;
                    }
                    port = Integer.parseInt(args[++i]);
                }
                case "--file", "-f" -> {
                    if (i + 1 >= args.length) {
                        printUsage();
                        return;
                    }
                    dataFile = Path.of(args[++i]);
                }
                case "--help", "-h" -> {
                    printUsage();
                    return;
                }
                default -> {
                    System.err.println("Unknown option: " + args[i]);
                    printUsage();
                    return;
                }
            }
        }

        LogKVServer server = new LogKVServer(port, dataFile);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.close();
            } catch (IOException ignored) {
            }
        }));
        System.out.println("LogKV server listening on port " + server.getPort() + " (data file: " + dataFile.toAbsolutePath() + ")");
        server.start();
    }

    private static void printUsage() {
        System.out.println("Usage: LogKVServer [--port <port>] [--file <path>]");
    }
}
