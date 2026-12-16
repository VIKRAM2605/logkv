package com.logkv;

import java.io.IOException;
import java.util.Arrays;

public class Main {

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            printUsage();
            return;
        }

        String mode = args[0];
        String[] subArgs = Arrays.copyOfRange(args, 1, args.length);
        switch (mode) {
            case "server" -> LogKVServer.main(subArgs);
            case "cli" -> LogKVCli.main(subArgs);
            case "--help", "-h", "help" -> printUsage();
            default -> {
                System.err.println("Unknown mode: " + mode);
                printUsage();
                System.exit(1);
            }
        }
    }

    private static void printUsage() {
        System.out.println("Usage:");
        System.out.println("  java -jar logkv-0.1.0.jar server [--port <port>] [--file <path>]");
        System.out.println("  java -jar logkv-0.1.0.jar cli [--host <host>] [--port <port>] [COMMAND...]");
        System.out.println("  java -jar logkv-0.1.0.jar cli --file <path> [COMMAND...]");
    }
}

