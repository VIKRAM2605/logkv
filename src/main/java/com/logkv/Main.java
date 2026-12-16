package com.logkv;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(
        name = "logkv",
        mixinStandardHelpOptions = true,
        version = "LogKV 0.1.0",
        description = "LogKV persistent append-only key-value store",
        subcommands = {
                Main.ServerCommand.class,
                LogKVCli.class
        }
)
public class Main implements Runnable {

    @Spec
    private CommandSpec spec;

    public static void main(String[] args) {
        CommandLine cmd = new CommandLine(new Main());
        cmd.setSubcommandsCaseInsensitive(true);
        int exitCode = cmd.execute(args);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    @Command(name = "server", mixinStandardHelpOptions = true, version = "LogKV 0.1.0", description = "Start the LogKV TCP server")
    static class ServerCommand implements Callable<Integer> {

        @Option(
                names = {"--port", "-p"},
                defaultValue = "7070",
                description = "TCP port to listen on (default: ${DEFAULT-VALUE})"
        )
        private int port;

        @Option(
                names = {"--file", "-f"},
                defaultValue = "logkv.data",
                description = "Path to the append-only log file (default: ${DEFAULT-VALUE})"
        )
        private Path dataFile;

        @Override
        public Integer call() throws IOException {
            LogKVServer.runServer(port, dataFile);
            return 0;
        }
    }
}
