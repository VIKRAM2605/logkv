package com.logkv;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;
import picocli.CommandLine.ScopeType;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;

@Command(
        name = "cli",
        mixinStandardHelpOptions = true,
        version = "LogKV 0.1.0",
        description = "CLI for the LogKV key-value store (runs interactive REPL if no subcommand is given)",
        subcommands = {
                LogKVCli.PutCommand.class,
                LogKVCli.GetCommand.class,
                LogKVCli.DeleteCommand.class,
                LogKVCli.PingCommand.class
        }
)
public class LogKVCli implements Callable<Integer> {

    @FunctionalInterface
    private interface CommandExecutor {
        String execute(String command) throws IOException;
    }

    @Spec
    private CommandSpec spec;

    @Option(
            names = {"--host", "-H"},
            scope = ScopeType.INHERIT,
            defaultValue = "localhost",
            description = "LogKV server host (default: ${DEFAULT-VALUE})"
    )
    private String host;

    @Option(
            names = {"--port", "-p"},
            scope = ScopeType.INHERIT,
            defaultValue = "7070",
            description = "LogKV server port (default: ${DEFAULT-VALUE})"
    )
    private int port;

    @Option(
            names = {"--file", "-f"},
            scope = ScopeType.INHERIT,
            description = "Open a local log file directly instead of connecting over TCP"
    )
    private Path localFile;

    private final InputStream in;

    public LogKVCli() {
        this(System.in);
    }

    public LogKVCli(InputStream in) {
        this.in = in;
    }

    public static void main(String[] args) {
        int exitCode = run(args, System.in, System.out, System.err);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    public static int run(String[] args, InputStream in, PrintStream out, PrintStream err) {
        CommandLine cmd = new CommandLine(new LogKVCli(in));
        cmd.setSubcommandsCaseInsensitive(true);
        cmd.setOut(new PrintWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), true));
        cmd.setErr(new PrintWriter(new OutputStreamWriter(err, StandardCharsets.UTF_8), true));
        int exitCode = cmd.execute(args);
        cmd.getOut().flush();
        cmd.getErr().flush();
        return exitCode;
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        PrintWriter err = spec.commandLine().getErr();
        try {
            if (localFile != null) {
                try (LogKVStore store = new LogKVStore(localFile)) {
                    String banner = "Opened LogKV store at " + localFile.toAbsolutePath();
                    return runInteractive(banner, out, cmd -> LogKVServer.executeCommand(store, cmd));
                }
            }
            try (Socket socket = new Socket(host, port);
                 BufferedReader serverIn = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter serverOut = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {
                String banner = "Connected to LogKV server at " + host + ":" + port;
                return runInteractive(banner, out, cmd -> {
                    serverOut.println(cmd);
                    return serverIn.readLine();
                });
            }
        } catch (IOException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    private int runInteractive(String banner, PrintWriter out, CommandExecutor executor) throws IOException {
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

    int executeSingleCommand(String commandLine, PrintWriter out, PrintWriter err) {
        try {
            String response;
            if (localFile != null) {
                try (LogKVStore store = new LogKVStore(localFile)) {
                    response = LogKVServer.executeCommand(store, commandLine);
                }
            } else {
                try (Socket socket = new Socket(host, port);
                     BufferedReader serverIn = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                     PrintWriter serverOut = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {
                    serverOut.println(commandLine);
                    response = serverIn.readLine();
                }
            }
            if (response == null) {
                err.println("Server closed connection without response");
                return 1;
            }
            if (response.startsWith("ERROR ")) {
                err.println(response);
                return 1;
            }
            out.println(response);
            return 0;
        } catch (IOException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    private static boolean containsWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean validateKeyArg(String key, PrintWriter err) {
        if (key == null || key.isEmpty() || containsWhitespace(key)) {
            err.println("ERROR Key must be non-empty and must not contain whitespace");
            return false;
        }
        return true;
    }

    private static boolean isQuit(String trimmed) {
        String upper = trimmed.toUpperCase(Locale.ROOT);
        return "QUIT".equals(upper) || "EXIT".equals(upper);
    }

    private static void printInteractiveHelp(PrintWriter out) {
        out.println("PUT <key> <value>  Store or overwrite a key");
        out.println("GET <key>          Fetch the value for a key");
        out.println("DELETE <key>       Delete a key with a tombstone");
        out.println("PING               Check connection");
        out.println("QUIT               Exit the CLI");
    }

    @Command(name = "put", mixinStandardHelpOptions = true, description = "Store or overwrite a key-value pair")
    static class PutCommand implements Callable<Integer> {

        @ParentCommand
        private LogKVCli parent;

        @Spec
        private CommandSpec spec;

        @Parameters(index = "0", paramLabel = "<key>", description = "Key to store")
        private String key;

        @Parameters(index = "1..*", arity = "1..*", paramLabel = "<value>", description = "Value to store")
        private List<String> valueParts;

        @Override
        public Integer call() {
            PrintWriter err = spec.commandLine().getErr();
            if (!validateKeyArg(key, err)) {
                return 1;
            }
            String value = String.join(" ", valueParts);
            return parent.executeSingleCommand("PUT " + key + " " + value, spec.commandLine().getOut(), err);
        }
    }

    @Command(name = "get", mixinStandardHelpOptions = true, description = "Fetch the value for a key")
    static class GetCommand implements Callable<Integer> {

        @ParentCommand
        private LogKVCli parent;

        @Spec
        private CommandSpec spec;

        @Parameters(index = "0", paramLabel = "<key>", description = "Key to look up")
        private String key;

        @Override
        public Integer call() {
            PrintWriter err = spec.commandLine().getErr();
            if (!validateKeyArg(key, err)) {
                return 1;
            }
            return parent.executeSingleCommand("GET " + key, spec.commandLine().getOut(), err);
        }
    }

    @Command(name = "delete", mixinStandardHelpOptions = true, description = "Delete a key using a tombstone")
    static class DeleteCommand implements Callable<Integer> {

        @ParentCommand
        private LogKVCli parent;

        @Spec
        private CommandSpec spec;

        @Parameters(index = "0", paramLabel = "<key>", description = "Key to delete")
        private String key;

        @Override
        public Integer call() {
            PrintWriter err = spec.commandLine().getErr();
            if (!validateKeyArg(key, err)) {
                return 1;
            }
            return parent.executeSingleCommand("DELETE " + key, spec.commandLine().getOut(), err);
        }
    }

    @Command(name = "ping", mixinStandardHelpOptions = true, description = "Check connection to the server or store")
    static class PingCommand implements Callable<Integer> {

        @ParentCommand
        private LogKVCli parent;

        @Spec
        private CommandSpec spec;

        @Override
        public Integer call() {
            return parent.executeSingleCommand("PING", spec.commandLine().getOut(), spec.commandLine().getErr());
        }
    }
}
