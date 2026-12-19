package cn.genesis.editor;

/**
 * 程序入口。必须在创建任何 JavaFX WebView 之前关闭 WebKit 的 HTTP/2 加载器：
 * 在部分受限网络环境中其静态初始化会尝试本机回环连接并失败，导致 WebView 无法加载页面。
 */
public final class Launcher {
    private Launcher() { }

    public static void main(String[] args) {
        System.setProperty("com.sun.webkit.useHTTP2Loader", "false");
        if (System.getProperty("file.encoding") == null) System.setProperty("file.encoding", "UTF-8");
        GenesisApp.launchApp(args);
    }
}
