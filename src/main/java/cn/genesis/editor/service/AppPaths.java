package cn.genesis.editor.service;

import cn.genesis.editor.util.Log;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** 应用数据目录：全部本地文件都放在用户数据目录下，不写入程序安装目录。 */
public final class AppPaths {
    public final Path dataDir;
    public final Path draftsDir;
    public final Path versionsDir;
    public final Path libraryDir;
    public final Path templatesDir;
    public final Path logsDir;

    private AppPaths(Path dataDir) {
        this.dataDir = dataDir;
        this.draftsDir = dataDir.resolve("drafts");
        this.versionsDir = dataDir.resolve("versions");
        this.libraryDir = dataDir.resolve("library");
        this.templatesDir = dataDir.resolve("templates");
        this.logsDir = dataDir.resolve("logs");
    }

    public static AppPaths init() {
        String override = System.getProperty("genesis.dataDir", "");
        if (override.isBlank()) override = System.getenv().getOrDefault("GENESIS_DATA_DIR", "");
        Path dir;
        if (!override.isBlank()) {
            dir = Paths.get(override).toAbsolutePath();
        } else {
            String appdata = System.getenv("APPDATA");
            if (appdata != null && !appdata.isBlank()) dir = Paths.get(appdata, "GenesisEditor");
            else dir = Paths.get(System.getProperty("user.home"), ".genesis-editor");
        }
        AppPaths p = new AppPaths(dir);
        try {
            for (Path d : new Path[]{p.dataDir, p.draftsDir, p.versionsDir, p.libraryDir, p.templatesDir, p.logsDir}) Files.createDirectories(d);
        } catch (IOException e) {
            Log.error("创建数据目录失败", e);
        }
        Log.init(p.logsDir.resolve("genesis.log"));
        return p;
    }

    /** 单元测试用：直接指定数据目录，不触碰真实用户目录与日志。 */
    static AppPaths forTest(Path dataDir) {
        AppPaths p = new AppPaths(dataDir.toAbsolutePath());
        try { Files.createDirectories(p.dataDir); } catch (IOException ignored) { }
        return p;
    }
}
