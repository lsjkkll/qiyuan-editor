package cn.genesis.editor.util;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** 轻量日志：写到应用数据目录 logs/genesis.log，便于排查问题。 */
public final class Log {
    private Log() {}

    private static volatile Path logFile;
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    public static void init(Path file) {
        logFile = file;
        try { if (file != null) Files.createDirectories(file.getParent()); } catch (Exception ignored) { }
    }

    public static void info(String msg) { write("INFO", msg, null); }
    public static void warn(String msg) { write("WARN", msg, null); }
    public static void error(String msg, Throwable t) { write("ERROR", msg, t); }
    public static void error(String msg) { write("ERROR", msg, null); }

    private static void write(String level, String msg, Throwable t) {
        String line = LocalDateTime.now().format(FMT) + " [" + level + "] " + msg;
        StringWriter sw = null;
        if (t != null) {
            sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            line += "\n" + sw;
        }
        String out = line + "\n";
        if ("ERROR".equals(level) || "WARN".equals(level)) System.err.print(out);
        Path f = logFile;
        if (f != null) {
            synchronized (Log.class) {
                try {
                    Files.writeString(f, out, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (Exception ignored) { }
            }
        }
    }
}
