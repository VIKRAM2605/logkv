package com.logkv;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class LogKVCli {

    @FunctionalInterface
    private interface CommandExecutor {
        String execute(String command) throws IOException;
    }

    public static void main(String[] args) {
        int exitCode = new LogKVCli().run(args, System.in, System.out, System.err);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    public int run(String[] args, InputStream in, PrintStream out, PrintStream err) {
        String host = "localhost";
        int port = LogKVServer.DEFAULT_PORT;
        Path localFile = null;
        List<String> commandParts = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!commandParts.isEmpty()) {
                commandParts.add(arg);
                continue;
            }
            switch (arg) {
                case "--host", "-H" -> {
                    if (i + 1 >= args.length) {
                        err.println("Missing value for " + arg);
                        printUsage(err);
                        return 1;
                    }
                    host = args[++i];
                }
                case "--port", "-p" -> {
                    if (i + 1 >= args.length) {
                        err.println("Missing value for " + arg);
                        printUsage(err);
                        return 1;
                    }
                    try {
                        port = Integer.parseInt(args[++i]);
                    } catch (NumberFormatException e) {
                        err.println("Invalid port: " + args[i]);
                        return 1;
                    }
                }
                case "--file", "-f" -> {
                    if (i + 1 >= args.length) {
                        err.println("Missing value for " + arg);
                        printUsage(err);
                        return 1;
                    }
                    localFile = Path.of(args[++i]);
                }
                case "--help", "-h" -> {
                    printUsage(out);
                    return 0;
                }
                default -> {
                    if (arg.startsWith("-")) {
                        err.println("Unknown option: " + arg);
                        printUsage(err);
                        return 1;
                    }
                    commandParts.add(arg);
                }
            }
        }

        try {
            if (localFile != null) {
                return runLocal(localFile, commandParts, in, out, err);
            }
            return runRemote(host, port, commandParts, in, out, err);
        } catch (IOException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    private int runLocal(Path dataFile, List<String> commandParts, InputStream in, PrintStream out, PrintStream err)
            throws IOException {
        try (LogKVStore store = new LogKVStore(dataFile)) {
            CommandExecutor executor = cmd -> LogKVServer.executeCommand(store, cmd);
            String banner = "Opened LogKV store at " + dataFile.toAbsolutePath();
            return executeSession(banner, commandParts, in, out, err, executor);
        }
    }

    private int runRemote(String host, int port, List<String> commandParts, InputStream in, PrintStream out, PrintStream err)
            throws IOException {
        try (Socket socket = new Socket(host, port);
             BufferedReader serverIn = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             PrintWriter serverOut = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {
            CommandExecutor executor = cmd -> {
                serverOut.println(cmd);
                return serverIn.readLine();
            };
            String banner = "Connected to LogKV server at " + host + ":" + port;
            return executeSession(banner, commandParts, in, out, err, executor);
        }
    }

    private int executeSession(String banner, List<String> commandParts, InputStream in, PrintStream out, PrintStream err,
                               CommandExecutor executor) throws IOException {
        if (!commandParts.isEmpty()) {
            String response = executor.execute(String.join(" ", commandParts));
            if (response == null) {
                err.println("Server closed connection without response");
                return 1;
            }
            out.println(response);
            return 0;
        }

        out.println(banner);
        out.println("Commands: PUT <key> <value>, GET <key>, DELETE <key>, PING, QUIT");
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        while (true) {
            out.print("logkv> ");
            out.flush();
            String line = reader.readLine();
            if (line == null) {
                break;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if ("HELP".equalsIgnoreCase(trimmed)) {
                printInteractiveHelp(out);
                continue;
            }
            String response = executor.execute(line);
            if (response == null) {
                out.println("Disconnected from server.");
                break;
            }
            out.println(response);
            if (isQuit(trimmed) && "BYE".equals(response)) {
                break;
            }
        }
        return 0;
    }

    private static boolean isQuit(String trimmed) {
        String upper = trimmed.toUpperCase(Locale.ROOT);
        return "QUIT".equals(upper) || "EXIT".equals(upper);
    }

    private static void printInteractiveHelp(PrintStream out) {
        out.println("PUT <key> <value>  Store or overwrite a key");
        out.println("GET <key>          Fetch the value for a key");
        out.println("DELETE <key>       Delete a key with a tombstone");
        out.println("PING               Check connection");
        out.println("QUIT               Exit the CLI");
    }

    private static void printUsage(PrintStream out) {
        out.println("Usage:");
        out.println("  LogKVCli [--host <host>] [--port <port>] [COMMAND...]");
        out.println("  LogKVCli --file <path> [COMMAND...]");
    }
}
