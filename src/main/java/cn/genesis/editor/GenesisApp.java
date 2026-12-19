package cn.genesis.editor;

import cn.genesis.editor.bridge.EditorBridge;
import cn.genesis.editor.service.AcceptanceRunner;
import cn.genesis.editor.service.AppPaths;
import cn.genesis.editor.service.ClipboardService;
import cn.genesis.editor.service.ExportService;
import cn.genesis.editor.service.HistoryService;
import cn.genesis.editor.service.LibraryService;
import cn.genesis.editor.service.ProjectService;
import cn.genesis.editor.service.SessionRegistry;
import cn.genesis.editor.service.SettingsService;
import cn.genesis.editor.service.TableFileService;
import cn.genesis.editor.service.TemplateService;
import cn.genesis.editor.service.UpdateService;
import cn.genesis.editor.util.ImageUtil;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import netscape.javascript.JSObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLDecoder;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 起源图文编辑器 JavaFX 宿主：窗口 + 单个 WebView（界面与编辑内核）+ 受限桥接 + genesis:// 资源协议。
 */
public class GenesisApp extends Application {
    public static final String VERSION = "1.0.2";
    /** 构建时间与 Git 提交（由 jar MANIFEST 写入，见 pom.xml / scripts/build.ps1） */
    public static String BUILD_TIME = "";
    public static String GIT_COMMIT = "";
    public static GenesisApp INSTANCE;
    public static AppPaths paths;
    public static SettingsService settings;
    public static SessionRegistry registry;
    public static LibraryService library;
    public static HistoryService history;
    public static TemplateService templates;
    public static ClipboardService clipboard;
    public static TableFileService tables;
    public static ProjectService projects;
    public static ExportService exports;
    public static UpdateService updates;
    public static EditorBridge bridge;

    /** 后台任务线程池（打开/保存/下载等 IO），以及导出渲染专用串行线程池。 */
    public static final ExecutorService pool = Executors.newFixedThreadPool(3, r -> daemon(r, "genesis-io"));
    public static final ExecutorService exportPool = Executors.newSingleThreadExecutor(r -> daemon(r, "genesis-export"));

    public Stage stage;
    public WebView webView;
    public WebEngine engine;
    private volatile boolean allowClose = false;
    public volatile boolean booted = false;
    /** 自检/自动化模式：由 AcceptanceRunner 驱动真实界面。 */
    public boolean testMode = false;

    private static final AtomicBoolean URL_FACTORY_SET = new AtomicBoolean(false);

    public static void launchApp(String[] args) {
        Application.launch(GenesisApp.class, args);
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    @Override
    public void start(Stage stage) throws Exception {
        INSTANCE = this;
        this.stage = stage;
        List<String> raw = new ArrayList<>(getParameters().getRaw());
        String selftestDir = null;
        List<String> openArgs = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            String a = raw.get(i);
            if ("--selftest".equals(a) && i + 1 < raw.size()) { selftestDir = raw.get(++i); testMode = true; }
            else if ("--open".equals(a) && i + 1 < raw.size()) { openArgs.add(raw.get(++i)); }
            else if ("--testmode".equals(a)) { testMode = true; }
            else if (!a.startsWith("--")) openArgs.add(a);
        }
        loadBuildInfo();
        paths = AppPaths.init();
        Log.info("启动起源图文编辑器 v" + VERSION + " 数据目录=" + paths.dataDir);
        settings = new SettingsService(paths);
        registry = new SessionRegistry();
        library = new LibraryService(paths, registry);
        history = new HistoryService(paths);
        templates = new TemplateService(paths, registry);
        clipboard = new ClipboardService();
        tables = new TableFileService();
        projects = new ProjectService(this);
        exports = new ExportService(this);
        updates = new UpdateService(this);
        bridge = new EditorBridge(this);

        if (URL_FACTORY_SET.compareAndSet(false, true)) {
            URL.setURLStreamHandlerFactory(protocol -> "genesis".equals(protocol) ? new GenesisUrlHandler() : null);
        }

        webView = new WebView();
        webView.setContextMenuEnabled(false);
        engine = webView.getEngine();
        engine.setJavaScriptEnabled(true);
        engine.setOnAlert(e -> Log.info("[JS alert] " + e.getData()));

        StackPane root = new StackPane(webView);
        Scene scene = new Scene(root, 1460, 920);
        stage.setScene(scene);
        stage.setTitle("起源图文编辑器");
        stage.setMinWidth(1020);
        stage.setMinHeight(680);
        try {
            var iconUrl = GenesisApp.class.getResource("/editor/icon.png");
            if (iconUrl != null) stage.getIcons().add(new javafx.scene.image.Image(iconUrl.toExternalForm()));
        } catch (Exception ignored) { }
        stage.centerOnScreen();

        final List<String> fOpenArgs = openArgs;
        final String fSelftestDir = selftestDir;
        engine.getLoadWorker().stateProperty().addListener((obs, old, st) -> {
            if (st == Worker.State.SUCCEEDED) {
                Platform.runLater(() -> onPageLoaded(fOpenArgs, fSelftestDir));
            } else if (st == Worker.State.FAILED) {
                Log.error("界面页面加载失败", engine.getLoadWorker().getException());
            }
        });
        stage.setOnCloseRequest(e -> {
            if (!allowClose) {
                e.consume();
                callApi("requestClose");
            }
        });
        engine.load("genesis://app/index.html");
        stage.show();
        webView.requestFocus();
    }

    private void onPageLoaded(List<String> openArgs, String selftestDir) {
        try {
            engine.executeScript("window.__bootErrors=[];window.addEventListener('error',function(e){try{window.__bootErrors.push(String(e.message)+' @'+(e.filename||'')+':'+e.lineno);}catch(_){}});");
            JSObject window = (JSObject) engine.executeScript("window");
            window.setMember("__host", bridge);
            // 把页面里的 console.error / 未捕获异常写入宿主日志，便于排查
            engine.executeScript("(function(){function fmt(a){return Array.prototype.slice.call(a).map(function(x){try{return (x&&x.stack)?x.stack:(typeof x==='object'?JSON.stringify(x):String(x));}catch(e){return String(x);}}).join(' ');}" +
                    "var oe=console.error;console.error=function(){try{window.__host.log('error',fmt(arguments));}catch(e){}try{oe.apply(console,arguments);}catch(e){}};" +
                    "var ow=console.warn;console.warn=function(){try{window.__host.log('warn',fmt(arguments));}catch(e){}try{ow.apply(console,arguments);}catch(e){}};" +
                    "window.addEventListener('unhandledrejection',function(e){try{window.__host.log('error','unhandledrejection: '+(e.reason&&e.reason.stack||e.reason));}catch(_){}});})();");
            engine.executeScript("G.App.boot();");
            callApi("boot", settings.jsonWithInfo(paths.dataDir, VERSION));
            booted = true;
            Log.info("界面初始化完成");
        } catch (Throwable t) {
            Log.error("界面初始化异常", t);
        }
        if (selftestDir != null) {
            // 自检模式：在真实界面中执行验收脚本并写出报告
            Thread t = new Thread(() -> {
                try {
                    AcceptanceRunner runner = new AcceptanceRunner(this, Path.of(selftestDir));
                    int code = runner.run();
                    Platform.runLater(() -> { allowClose = true; stage.close(); });
                    Thread.sleep(300);
                    System.exit(code);
                } catch (Throwable e) {
                    Log.error("自检异常", e);
                    try { java.nio.file.Files.writeString(Path.of(selftestDir, "selftest-error.txt"), String.valueOf(e), StandardCharsets.UTF_8); } catch (Exception ignored) { }
                    System.exit(2);
                }
            }, "genesis-selftest");
            t.setDaemon(true);
            t.start();
            return;
        }
        // 正常启动：恢复上次会话 / 打开命令行文件
        projects.startup(openArgs);
    }

    /** 允许关闭窗口（JS 确认后调用，或自检结束）。 */
    private static void loadBuildInfo() {
        try (InputStream in = GenesisApp.class.getResourceAsStream("/META-INF/MANIFEST.MF")) {
            if (in == null) return;
            java.util.jar.Manifest mf = new java.util.jar.Manifest(in);
            java.util.jar.Attributes a = mf.getMainAttributes();
            if (a.getValue("Build-Time") != null) BUILD_TIME = a.getValue("Build-Time");
            if (a.getValue("Git-Commit") != null) GIT_COMMIT = a.getValue("Git-Commit");
        } catch (Exception ignored) { }
    }

    public void confirmExit() { confirmExit(false); }

    /** keepDrafts=true 表示“保留草稿并退出”（草稿与会话保留，下次启动恢复）；false 为放弃/保存后退出（清理草稿）。 */
    public void confirmExit(boolean keepDrafts) {
        if (allowClose) return;
        try {
            projects.onAppExit(keepDrafts);
        } catch (Exception e) {
            // 会话文件写入失败：保持窗口打开并保持草稿原样，由用户重试或另选「保存工程并退出」
            Log.error("无法保存退出会话，已取消退出", e);
            callApi("showToast", "保存会话失败，已取消退出。请检查数据目录的磁盘空间与权限后重试。", true, 6000);
            return;
        }
        allowClose = true;
        Platform.runLater(() -> { stage.close(); Platform.exit(); });
        // 兜底：若 JavaFX 因某些原因未退出，强制结束进程（保留足够时间让正常退出流程完成）
        Thread t = new Thread(() -> { try { Thread.sleep(4000); } catch (InterruptedException ignored) { } Runtime.getRuntime().halt(0); }, "genesis-exit");
        t.setDaemon(true);
        t.start();
    }

    public void setAllowClose(boolean v) { allowClose = v; }

    // ============================================================
    // FX 线程与 JS 调用工具
    // ============================================================
    public static <T> T fx(Callable<T> c) {
        if (Platform.isFxApplicationThread()) {
            try { return c.call(); } catch (Exception e) { throw new RuntimeException(e); }
        }
        FutureTask<T> task = new FutureTask<>(c);
        Platform.runLater(task);
        try { return task.get(120, TimeUnit.SECONDS); } catch (Exception e) { throw new RuntimeException(e); }
    }

    public static void fxRun(Runnable r) {
        if (Platform.isFxApplicationThread()) r.run(); else Platform.runLater(r);
    }

    /** 在页面中执行脚本并返回字符串结果（可在任意线程调用）。 */
    public String js(String script) {
        try {
            return fx(() -> {
                Object o = engine.executeScript(script);
                if (o == null) return null;
                if (o instanceof String s) return s;
                if (o instanceof netscape.javascript.JSObject) return null;
                return String.valueOf(o);
            });
        } catch (Exception e) {
            Log.warn("执行脚本失败: " + e.getMessage());
            return null;
        }
    }

    /** 以 JSON 字符串字面量形式安全嵌入 JS 源码。 */
    public static String jsStr(String s) {
        return Json.write(s == null ? "" : s);
    }

    private static String jsArg(Object o) {
        if (o == null) return "null";
        if (o instanceof Number || o instanceof Boolean) return o.toString();
        return Json.write(String.valueOf(o));
    }

    /** 调用页面中的 window.__genesisAPI.<method>(args...)；可从任意线程调用。 */
    public static void callApi(String method, Object... args) {
        GenesisApp app = INSTANCE;
        if (app == null || app.engine == null) return;
        StringBuilder sb = new StringBuilder("(function(){try{var a=window.__genesisAPI;if(a&&typeof a.").append(method).append("==='function')return a.").append(method).append("(");
        for (int i = 0; i < args.length; i++) { if (i > 0) sb.append(','); sb.append(jsArg(args[i])); }
        sb.append(");}catch(e){console.error('api.").append(method).append(" failed',e);}})()");
        String script = sb.toString();
        Runnable r = () -> {
            try { app.engine.executeScript(script); } catch (Throwable e) { Log.warn("callApi " + method + " 失败: " + e.getMessage()); }
        };
        if (Platform.isFxApplicationThread()) r.run(); else Platform.runLater(r);
    }

    // ============================================================
    // genesis:// 自定义协议
    // ============================================================
    static final class GenesisUrlHandler extends URLStreamHandler {
        @Override
        protected URLConnection openConnection(URL u) {
            return new URLConnection(u) {
                private InputStream stream;
                private String ct = "application/octet-stream";

                @Override public void connect() throws IOException {
                    if (stream != null) return;
                    String host = u.getHost();
                    String path = u.getPath();
                    if ("app".equals(host)) {
                        String rel = path.startsWith("/") ? path.substring(1) : path;
                        if (rel.contains("..")) throw new IOException("非法路径");
                        InputStream in = GenesisApp.class.getResourceAsStream("/editor/" + rel);
                        if (in == null) throw new IOException("资源不存在: " + rel);
                        stream = in;
                        ct = contentTypeFor(rel);
                    } else if ("asset".equals(host)) {
                        String[] seg = segs(path, 2);
                        byte[] b = registry == null ? null : registry.assetBytes(seg[0], seg[1]);
                        if (b == null) throw new IOException("图片不存在");
                        stream = new java.io.ByteArrayInputStream(b);
                        ct = ImageUtil.sniffMime(b);
                        if (ct == null) ct = "application/octet-stream";
                    } else if ("thumb".equals(host)) {
                        String[] seg = segs(path, 2);
                        byte[] b = registry == null ? null : registry.thumbBytes(seg[0], seg[1]);
                        if (b == null) throw new IOException("缩略图不存在");
                        stream = new java.io.ByteArrayInputStream(b);
                        ct = "image/jpeg";
                        String m = ImageUtil.sniffMime(b);
                        if (m != null) ct = m;
                    } else if ("lib".equals(host)) {
                        String id = URLDecoder.decode(path.startsWith("/") ? path.substring(1) : path, StandardCharsets.UTF_8);
                        byte[] b = library == null ? null : library.imageBytes(id);
                        if (b == null) throw new IOException("素材不存在");
                        stream = new java.io.ByteArrayInputStream(b);
                        ct = ImageUtil.sniffMime(b);
                        if (ct == null) ct = "application/octet-stream";
                    } else {
                        throw new IOException("未知协议主机: " + host);
                    }
                }

                @Override public InputStream getInputStream() throws IOException { connect(); return stream; }
                @Override public long getContentLengthLong() {
                    try { connect(); } catch (IOException e) { return 0; }
                    try { return stream instanceof java.io.ByteArrayInputStream b ? b.available() : -1; } catch (Exception e) { return -1; }
                }
                @Override public String getContentType() { try { connect(); } catch (IOException e) { return "text/plain"; } return ct; }
            };
        }

        private static String[] segs(String path, int n) throws IOException {
            String p = path.startsWith("/") ? path.substring(1) : path;
            String[] parts = p.split("/");
            if (parts.length < n) throw new IOException("协议地址不完整");
            String[] out = new String[n];
            for (int i = 0; i < n; i++) out[i] = URLDecoder.decode(parts[i], StandardCharsets.UTF_8);
            return out;
        }

        private static String contentTypeFor(String rel) {
            String l = rel.toLowerCase();
            if (l.endsWith(".html") || l.endsWith(".htm")) return "text/html";
            if (l.endsWith(".js")) return "application/javascript";
            if (l.endsWith(".css")) return "text/css";
            if (l.endsWith(".svg")) return "image/svg+xml";
            if (l.endsWith(".png")) return "image/png";
            if (l.endsWith(".json")) return "application/json";
            if (l.endsWith(".woff2")) return "font/woff2";
            return "application/octet-stream";
        }
    }
}
