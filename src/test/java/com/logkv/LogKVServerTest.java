package com.logkv;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogKVServerTest {

    @TempDir
    Path tempDir;

    @Test
    void tcpServerSupportsPutGetDeleteAndPersistsAcrossRestart() throws IOException {
        Path dbFile = tempDir.resolve("server.kvlog");

        try (LogKVServer server = new LogKVServer(0, dbFile)) {
            server.startAsync();
            int port = server.getPort();

            try (Socket socket = new Socket("localhost", port);
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

                out.println("PING");
                assertEquals("PONG", in.readLine());

                out.println("PUT greeting hello world");
                assertEquals("OK", in.readLine());

                out.println("PUT temp 123");
                assertEquals("OK", in.readLine());

                out.println("GET greeting");
                assertEquals("VALUE hello world", in.readLine());

                out.println("DELETE temp");
                assertEquals("OK", in.readLine());

                out.println("DELETE temp");
                assertEquals("NOT_FOUND", in.readLine());

                out.println("GET temp");
                assertEquals("NOT_FOUND", in.readLine());

                out.println("QUIT");
                assertEquals("BYE", in.readLine());
            }
        }

        try (LogKVServer restarted = new LogKVServer(0, dbFile)) {
            restarted.startAsync();
            int port = restarted.getPort();

            try (Socket socket = new Socket("localhost", port);
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true)) {

                out.println("GET greeting");
                assertEquals("VALUE hello world", in.readLine());

                out.println("GET temp");
                assertEquals("NOT_FOUND", in.readLine());
            }
        }
    }

    @Test
    void tcpServerHandlesInvalidCommandsAndMultipleClients() throws IOException {
        Path dbFile = tempDir.resolve("multi.kvlog");

        try (LogKVServer server = new LogKVServer(0, dbFile)) {
            server.startAsync();
            int port = server.getPort();

            try (Socket c1 = new Socket("localhost", port);
                 BufferedReader in1 = new BufferedReader(new InputStreamReader(c1.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out1 = new PrintWriter(new OutputStreamWriter(c1.getOutputStream(), StandardCharsets.UTF_8), true);
                 Socket c2 = new Socket("localhost", port);
                 BufferedReader in2 = new BufferedReader(new InputStreamReader(c2.getInputStream(), StandardCharsets.UTF_8));
                 PrintWriter out2 = new PrintWriter(new OutputStreamWriter(c2.getOutputStream(), StandardCharsets.UTF_8), true)) {

                out1.println("PUT alpha 10");
                assertEquals("OK", in1.readLine());

                out2.println("GET alpha");
                assertEquals("VALUE 10", in2.readLine());

                out2.println("PUT missingValue");
                assertTrue(in2.readLine().startsWith("ERROR "));

                out2.println("UNKNOWN x");
                assertTrue(in2.readLine().startsWith("ERROR "));
            }
        }
    }

    @Test
    void cliWorksInRemoteOneShotAndLocalInteractiveModes() throws IOException {
        Path remoteFile = tempDir.resolve("cli-remote.kvlog");
        try (LogKVServer server = new LogKVServer(0, remoteFile)) {
            server.startAsync();
            String portArg = String.valueOf(server.getPort());

            ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
            ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
            int code1 = LogKVCli.run(
                    new String[]{"--host", "localhost", "--port", portArg, "put", "city", "New", "Delhi"},
                    new ByteArrayInputStream(new byte[0]),
                    new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                    new PrintStream(errBytes, true, StandardCharsets.UTF_8)
            );
            assertEquals(0, code1);
            assertEquals("OK", outBytes.toString(StandardCharsets.UTF_8).trim());

            ByteArrayOutputStream getOut = new ByteArrayOutputStream();
            int code2 = LogKVCli.run(
                    new String[]{"get", "--port", portArg, "city"},
                    new ByteArrayInputStream(new byte[0]),
                    new PrintStream(getOut, true, StandardCharsets.UTF_8),
                    new PrintStream(errBytes, true, StandardCharsets.UTF_8)
            );
            assertEquals(0, code2);
            assertEquals("VALUE New Delhi", getOut.toString(StandardCharsets.UTF_8).trim());

            ByteArrayOutputStream pingOut = new ByteArrayOutputStream();
            int code3 = LogKVCli.run(
                    new String[]{"--port", portArg, "PING"},
                    new ByteArrayInputStream(new byte[0]),
                    new PrintStream(pingOut, true, StandardCharsets.UTF_8),
                    new PrintStream(errBytes, true, StandardCharsets.UTF_8)
            );
            assertEquals(0, code3);
            assertEquals("PONG", pingOut.toString(StandardCharsets.UTF_8).trim());

            ByteArrayOutputStream delOut = new ByteArrayOutputStream();
            int code4 = LogKVCli.run(
                    new String[]{"--port", portArg, "delete", "city"},
                    new ByteArrayInputStream(new byte[0]),
                    new PrintStream(delOut, true, StandardCharsets.UTF_8),
                    new PrintStream(errBytes, true, StandardCharsets.UTF_8)
            );
            assertEquals(0, code4);
            assertEquals("OK", delOut.toString(StandardCharsets.UTF_8).trim());
        }

        ByteArrayOutputStream helpOut = new ByteArrayOutputStream();
        ByteArrayOutputStream helpErr = new ByteArrayOutputStream();
        int helpCode = LogKVCli.run(
                new String[]{"--help"},
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(helpOut, true, StandardCharsets.UTF_8),
                new PrintStream(helpErr, true, StandardCharsets.UTF_8)
        );
        assertEquals(0, helpCode);
        String helpText = helpOut.toString(StandardCharsets.UTF_8);
        assertTrue(helpText.contains("put"));
        assertTrue(helpText.contains("get"));
        assertTrue(helpText.contains("delete"));
        assertTrue(helpText.contains("ping"));

        Path localFile = tempDir.resolve("cli-local.kvlog");
        ByteArrayOutputStream badKeyOut = new ByteArrayOutputStream();
        ByteArrayOutputStream badKeyErr = new ByteArrayOutputStream();
        int badCode = LogKVCli.run(
                new String[]{"--file", localFile.toString(), "put", "bad key", "value"},
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(badKeyOut, true, StandardCharsets.UTF_8),
                new PrintStream(badKeyErr, true, StandardCharsets.UTF_8)
        );
        assertEquals(1, badCode);
        assertTrue(badKeyErr.toString(StandardCharsets.UTF_8).contains("ERROR"));

        String script = "PUT lang Java 17\nGET lang\nDELETE lang\nGET lang\nQUIT\n";
        ByteArrayOutputStream interactiveOut = new ByteArrayOutputStream();
        ByteArrayOutputStream interactiveErr = new ByteArrayOutputStream();
        int localCode = LogKVCli.run(
                new String[]{"--file", localFile.toString()},
                new ByteArrayInputStream(script.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(interactiveOut, true, StandardCharsets.UTF_8),
                new PrintStream(interactiveErr, true, StandardCharsets.UTF_8)
        );
        assertEquals(0, localCode);
        String output = interactiveOut.toString(StandardCharsets.UTF_8);
        assertTrue(output.contains("OK"));
        assertTrue(output.contains("VALUE Java 17"));
        assertTrue(output.contains("NOT_FOUND"));
        assertTrue(output.contains("BYE"));
    }
}

