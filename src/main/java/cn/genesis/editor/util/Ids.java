package cn.genesis.editor.util;

import java.util.UUID;

/** 标识符生成工具。 */
public final class Ids {
    private Ids() {}

    /** 文档 id：d + 12 位十六进制。 */
    public static String docId() {
        return "d" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /** 版本 id。 */
    public static String versionId() {
        return "v" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    /** 时间戳字符串（ISO-8601，本地时区偏移）。 */
    public static String nowIso() {
        return java.time.OffsetDateTime.now().withNano(0).toString();
    }
}
