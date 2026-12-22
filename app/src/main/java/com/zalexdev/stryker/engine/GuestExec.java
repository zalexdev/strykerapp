package com.zalexdev.stryker.engine;


import com.jcraft.jsch.ChannelExec;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import com.stryker.terminal.bridge.StrykerLog;

public final class GuestExec {

    private static final String TAG = "GuestExec";
    private static final String EXIT_SENTINEL = "__STRYKER_EXIT__";
    private static final String JOB_EOF = "__STRYKER_JOB_EOF__";
    private static final String JOB_DIR = "/tmp";
    private static final java.util.concurrent.atomic.AtomicLong JOB_SEQ =
            new java.util.concurrent.atomic.AtomicLong();
    private static final int READ_TIMEOUT_MS = 90_000;

    private GuestExec() {}

    // Per-session nonce: output from the command (a banner, an SSID, ...)
    // containing the old fixed marker must not fake completion/exit 0.
    // Session's reader translates the real nonce line back to the plain
    // EXIT_SENTINEL prefix existing consumers check for, and swallows
    // marker-like lines that do not carry this session's nonce.
    private static String newSentinel() {
        return EXIT_SENTINEL + java.util.UUID.randomUUID().toString().replace("-", "") + ":";
    }

    private static String wrap(String command, String sentinel) {
        return "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/snap/bin${PATH:+:$PATH}; "
                + "export HOME=/root LANG=C.UTF-8; "
                + command
                + "\nprintf '\\n" + sentinel + "%s\\n' \"$?\"\n";
    }

    private static String wrapJob(String command, String jobId, String sentinel) {
        String script = JOB_DIR + "/stryker-" + jobId + ".sh";
        String pidFile = JOB_DIR + "/stryker-" + jobId + ".pid";
        String eof = JOB_EOF + sentinel.substring(EXIT_SENTINEL.length());
        return "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/snap/bin${PATH:+:$PATH}; "
                + "export HOME=/root LANG=C.UTF-8; "
                + "cat > " + script + " <<'" + eof + "'\n"
                + "echo $$ > " + pidFile + "\n"
                + command + "\n"
                + eof + "\n"
                + "if command -v setsid >/dev/null 2>&1; then setsid sh " + script + " & "
                + "else sh " + script + " & fi\n"
                + "__stryker_job=$!\n"
                + "wait $__stryker_job\n"
                + "printf '\\n" + sentinel + "%s\\n' \"$?\"\n"
                + "rm -f " + script + " " + pidFile + "\n";
    }

    private static void killJob(String jobId) {
        final String pidFile = JOB_DIR + "/stryker-" + jobId + ".pid";
        final String cmd =
                "if [ -f " + pidFile + " ]; then __g=$(cat " + pidFile + " 2>/dev/null); "
                        + "if [ -n \"$__g\" ]; then kill -TERM -$__g 2>/dev/null || kill -TERM $__g 2>/dev/null; "
                        + "sleep 1; kill -KILL -$__g 2>/dev/null || kill -KILL $__g 2>/dev/null; fi; fi; "
                        + "rm -f " + JOB_DIR + "/stryker-" + jobId + ".sh " + pidFile;
        new Thread(() -> run(cmd), "guest-killjob").start();
    }

    public static ArrayList<String> run(String command) {
        ArrayList<String> out = new ArrayList<>();
        Session s = null;
        try {
            s = open(command);
            s.setReadTimeout(READ_TIMEOUT_MS);
            String line;
            while ((line = s.readLine()) != null) {
                if (line.startsWith(EXIT_SENTINEL)) {
                    try { s.exitCode = Integer.parseInt(line.substring(EXIT_SENTINEL.length()).trim()); }
                    catch (NumberFormatException ignored) {}
                    break;
                }
                out.add(line);
            }
        } catch (java.net.SocketTimeoutException te) {
            StrykerLog.w(TAG, "run timed out: " + shortCmd(command));
            logToStore("guest command timed out after " + (READ_TIMEOUT_MS / 1000)
                    + "s with no output (hung?) · " + shortCmd(command));
        } catch (IOException e) {
            StrykerLog.w(TAG, "run failed: " + e.getMessage());
            logToStore("guest exec failed — no ssh session to the guest on :"
                    + GuestSsh.port() + " (" + e.getMessage() + ") · " + shortCmd(command));
        } finally {
            if (s != null) s.close();
        }
        if (out.isEmpty() && (s == null || s.exitCode != 0)) {
            StrykerLog.w(TAG, "guest command produced no output: " + shortCmd(command));
        }
        return out;
    }

    static void logToStore(String msg) {
        try {
            com.zalexdev.stryker.logger.LogStore st = com.zalexdev.stryker.logger.LogStore.peek();
            if (st != null) st.add(levelOf(msg), "guest", msg);
        } catch (Throwable ignored) {}
    }

    private static int levelOf(String msg) {
        if (msg == null) return com.zalexdev.stryker.logger.LogEntry.INFO;
        String lower = msg.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("failed") || lower.contains("could not") || lower.contains("cannot")
                || lower.contains("unreachable") || lower.contains("timed out")
                || lower.contains("refused") || lower.contains("no ssh session")) {
            return com.zalexdev.stryker.logger.LogEntry.ERR;
        }
        if (lower.contains("falling back") || lower.contains("retry") || lower.contains("no host")
                || lower.contains("stray") || lower.contains("bootstrapping")) {
            return com.zalexdev.stryker.logger.LogEntry.WARN;
        }
        return com.zalexdev.stryker.logger.LogEntry.INFO;
    }

    private static String shortCmd(String c) {
        if (c == null) return "";
        c = c.replace('\n', ' ').trim();
        return c.length() > 90 ? c.substring(0, 90) + "…" : c;
    }

    public static Session open(String command) throws IOException {
        return connect(command, null);
    }

    public static Session openJob(String command) throws IOException {
        return connect(command, Long.toHexString(System.nanoTime()) + "-" + JOB_SEQ.incrementAndGet());
    }

    private static Session connect(String command, String jobId) throws IOException {
        String sentinel = newSentinel();
        String payload = jobId == null ? wrap(command, sentinel)
                : wrapJob(command, jobId, sentinel);
        try {
            ChannelExec channel = GuestSsh.exec("sh -c " + singleQuote(payload));
            InputStream input = channel.getInputStream();
            channel.connect(20_000);
            return new Session(channel, input, jobId, sentinel);
        } catch (com.jcraft.jsch.JSchException e) {
            GuestSsh.dropIfDead();
            throw new IOException(e.getMessage(), e);
        }
    }

    private static String singleQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    public static java.util.List<String> wirelessInterfaces() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String l : run("iw dev 2>/dev/null | awk '$1==\"Interface\"{print $2}'")) {
            if (l != null && !l.trim().isEmpty()) out.add(l.trim());
        }
        return out;
    }

    public static boolean ping(int timeoutMs) {
        return GuestSsh.ping(timeoutMs);
    }

    public static final class Session {

        private final ChannelExec channel;
        public final InputStream input;
        public final BufferedReader reader;
        public volatile int exitCode = -1;

        private final String jobId;
        private final String sentinel;
        private volatile boolean closed;

        Session(ChannelExec channel, InputStream input, String jobId, String sentinel) {
            this.channel = channel;
            this.jobId = jobId;
            this.sentinel = sentinel;
            this.input = input;
            this.reader = new SentinelReader(
                    new InputStreamReader(input, StandardCharsets.UTF_8), sentinel);
        }

        // Drops marker-like lines without this session's nonce and
        // rewrites the real completion line to the plain prefix.
        private static final class SentinelReader extends BufferedReader {
            private final String sentinel;
            private String pending = "";

            SentinelReader(java.io.Reader in, String sentinel) {
                super(in);
                this.sentinel = sentinel;
            }

            @Override
            public String readLine() throws IOException {
                if (!pending.isEmpty()) {
                    // Remainder of a line partially consumed via read().
                    int nl = pending.indexOf('\n');
                    if (nl >= 0) {
                        String line = pending.substring(0, nl);
                        pending = pending.substring(nl + 1);
                        return line;
                    }
                    String prefix = pending;
                    pending = "";
                    String rest = readLine();
                    return rest == null ? prefix : prefix + rest;
                }
                String line;
                while ((line = super.readLine()) != null) {
                    if (line.startsWith(sentinel)) {
                        return EXIT_SENTINEL + line.substring(sentinel.length());
                    }
                    if (line.startsWith(EXIT_SENTINEL)) continue;
                    return line;
                }
                return null;
            }

            @Override
            public int read(char[] cbuf, int off, int len) throws IOException {
                if (len == 0) return 0;
                if (pending.isEmpty()) {
                    String line = readLine();
                    if (line == null) return -1;
                    pending = line + "\n";
                }
                int n = Math.min(len, pending.length());
                pending.getChars(0, n, cbuf, off);
                pending = pending.substring(n);
                return n;
            }

            @Override
            public int read() throws IOException {
                char[] one = new char[1];
                int n = read(one, 0, 1);
                return n < 0 ? -1 : one[0];
            }
        }

        public static final String SENTINEL = EXIT_SENTINEL;

        // Per-session read timeout. This must NOT call
        // channel.getSession().setTimeout(): the SSH session (and its
        // socket) is shared by every concurrent guest command, so one
        // caller's timeout used to apply to all of them. Instead a pump
        // thread feeds a queue and readLine()/read() poll it with the
        // deadline. Do not mix these with direct reader use.
        private volatile int readTimeoutMs = 0;
        private final java.util.concurrent.BlockingQueue<Object> queue =
                new java.util.concurrent.LinkedBlockingQueue<>();
        private volatile boolean pumpStarted = false;
        private String chunkPending = "";
        private static final Object EOF = new Object();

        public void setReadTimeout(int ms) {
            readTimeoutMs = ms;
        }

        private void startPump() {
            if (pumpStarted) return;
            synchronized (this) {
                if (pumpStarted) return;
                pumpStarted = true;
            }
            Thread pump = new Thread(() -> {
                try {
                    String line;
                    while ((line = reader.readLine()) != null) queue.offer(line);
                } catch (IOException e) {
                    queue.offer(e);
                    return;
                }
                queue.offer(EOF);
            }, "guest-exec-pump");
            pump.setDaemon(true);
            pump.start();
        }

        public String readLine() throws IOException {
            startPump();
            Object item;
            try {
                item = readTimeoutMs > 0
                        ? queue.poll(readTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                        : queue.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
            if (item == null) {
                throw new java.net.SocketTimeoutException("guest read timed out");
            }
            if (item == EOF) {
                queue.offer(EOF);
                return null;
            }
            if (item instanceof IOException) throw (IOException) item;
            return (String) item;
        }

        public int read(char[] buf) throws IOException {
            if (chunkPending.isEmpty()) {
                String line = readLine();
                if (line == null) return -1;
                chunkPending = line + "\n";
            }
            int n = Math.min(buf.length, chunkPending.length());
            chunkPending.getChars(0, n, buf, 0);
            chunkPending = chunkPending.substring(n);
            return n;
        }

        public void close() {
            boolean first = !closed;
            closed = true;
            try { channel.disconnect(); } catch (Exception ignored) {}
            if (first && jobId != null) killJob(jobId);
        }
    }
}
