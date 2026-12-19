package cn.genesis.editor.service;

import cn.genesis.editor.GenesisApp;
import cn.genesis.editor.util.Json;
import cn.genesis.editor.util.Log;
import com.fasterxml.jackson.databind.node.ArrayNode;
import javafx.stage.FileChooser;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 表格数据导入：支持 CSV / TSV / TXT（UTF-8 或 GBK）与 XLSX（读取第一个工作表，不依赖第三方 Office 库）。
 */
public final class TableFileService {
    private static final int MAX_ROWS = 2000;
    private static final int MAX_COLS = 40;
    private static final long MAX_FILE = 16L * 1024 * 1024;

    public String readTableDialog() {
        File f = GenesisApp.fx(() -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("导入表格数据（CSV / TSV / Excel）");
            fc.getExtensionFilters().addAll(
                    new FileChooser.ExtensionFilter("表格文件 (*.csv;*.tsv;*.txt;*.xlsx)", "*.csv", "*.tsv", "*.txt", "*.xlsx"),
                    new FileChooser.ExtensionFilter("CSV / TSV 文本表格", "*.csv", "*.tsv", "*.txt"),
                    new FileChooser.ExtensionFilter("Excel 工作簿 (*.xlsx)", "*.xlsx"),
                    new FileChooser.ExtensionFilter("所有文件", "*.*"));
            return fc.showOpenDialog(GenesisApp.INSTANCE.stage);
        });
        if (f == null) return Json.write(Json.obj("ok", false, "canceled", true));
        try {
            return readFile(f.toPath());
        } catch (Exception e) {
            Log.warn("读取表格文件失败: " + e.getMessage());
            return Json.write(Json.obj("ok", false, "error", "读取失败：" + e.getMessage()));
        }
    }

    public static String readFile(Path file) throws Exception {
        if (Files.size(file) > MAX_FILE) return Json.write(Json.obj("ok", false, "error", "文件过大（超过 16MB）"));
        String name = file.getFileName().toString();
        String lower = name.toLowerCase();
        List<List<String>> rows;
        if (lower.endsWith(".xlsx")) {
            rows = parseXlsx(file);
        } else {
            byte[] bytes = Files.readAllBytes(file);
            String text = decodeText(bytes);
            char delim = lower.endsWith(".tsv") ? '\t' : detectDelimiter(text);
            rows = parseDelimited(text, delim);
        }
        // 去掉全空行、限制行列数
        List<List<String>> clean = new ArrayList<>();
        for (List<String> r : rows) {
            boolean any = false;
            for (String c : r) if (c != null && !c.isBlank()) { any = true; break; }
            if (any) clean.add(r);
            if (clean.size() >= MAX_ROWS) break;
        }
        ArrayNode arr = Json.arr();
        int cols = 0;
        for (List<String> r : clean) cols = Math.max(cols, r.size());
        cols = Math.min(cols, MAX_COLS);
        for (List<String> r : clean) {
            ArrayNode ra = Json.arr();
            for (int i = 0; i < cols; i++) ra.add(i < r.size() && r.get(i) != null ? r.get(i).trim() : "");
            arr.add(ra);
        }
        return Json.write(Json.obj("ok", true, "name", name, "rows", arr));
    }

    static String decodeText(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF)
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE)
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            try { return Charset.forName("GBK").decode(ByteBuffer.wrap(bytes)).toString(); }
            catch (Exception e2) { return new String(bytes, StandardCharsets.UTF_8); }
        }
    }

    static char detectDelimiter(String text) {
        String head = text.length() > 4000 ? text.substring(0, 4000) : text;
        int tabs = 0, commas = 0;
        boolean inQ = false;
        for (int i = 0; i < head.length(); i++) {
            char c = head.charAt(i);
            if (c == '"') inQ = !inQ;
            else if (!inQ) { if (c == '\t') tabs++; else if (c == ',') commas++; }
        }
        return tabs >= commas && tabs > 0 ? '\t' : ',';
    }

    /** RFC 4180 风格的分隔文本解析：支持引号包裹、双引号转义、字段内换行。 */
    public static List<List<String>> parseDelimited(String text, char delim) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQ = false, any = false;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (inQ) {
                if (c == '"') {
                    if (i + 1 < n && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                    else inQ = false;
                } else cell.append(c);
            } else {
                if (c == '"' && cell.length() == 0) { inQ = true; any = true; }
                else if (c == delim) { row.add(cell.toString()); cell.setLength(0); any = true; }
                else if (c == '\r') { /* skip */ }
                else if (c == '\n') { row.add(cell.toString()); cell.setLength(0); rows.add(row); row = new ArrayList<>(); any = false; }
                else cell.append(c);
            }
        }
        if (cell.length() > 0 || any || !row.isEmpty()) { row.add(cell.toString()); rows.add(row); }
        return rows;
    }

    /** 解析 XLSX 第一个工作表为二维文本数组。 */
    public static List<List<String>> parseXlsx(Path file) throws Exception {
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            List<String> shared = new ArrayList<>();
            ZipEntry ss = findEntry(zip, "xl/sharedStrings.xml");
            if (ss != null) {
                String xml = readAll(zip, ss);
                Document d = Jsoup.parse(xml, "", Parser.xmlParser());
                for (Element si : d.select("si")) {
                    StringBuilder sb = new StringBuilder();
                    for (Element t : si.select("t")) sb.append(t.text());
                    shared.add(sb.toString());
                }
            }
            ZipEntry sheet = null;
            // 优先按 workbook 关系找第一张表，失败则取名称排序后的第一个 sheet
            ZipEntry wb = findEntry(zip, "xl/workbook.xml");
            if (wb != null) {
                try {
                    Document d = Jsoup.parse(readAll(zip, wb), "", Parser.xmlParser());
                    Element s = d.selectFirst("sheet");
                    if (s != null) {
                        String rid = s.attr("r:id");
                        if (rid.isBlank()) rid = s.attr("id");
                        ZipEntry rels = findEntry(zip, "xl/_rels/workbook.xml.rels");
                        if (rels != null && !rid.isBlank()) {
                            Document rd = Jsoup.parse(readAll(zip, rels), "", Parser.xmlParser());
                            for (Element rel : rd.select("Relationship")) {
                                if (rid.equals(rel.attr("Id"))) {
                                    String target = rel.attr("Target");
                                    if (target.startsWith("/")) target = target.substring(1);
                                    else if (!target.startsWith("xl/")) target = "xl/" + target;
                                    sheet = findEntry(zip, target.replace("xl/../", ""));
                                    break;
                                }
                            }
                        }
                    }
                } catch (Exception ignored) { }
            }
            if (sheet == null) {
                List<String> names = new ArrayList<>();
                Enumeration<? extends ZipEntry> en = zip.entries();
                while (en.hasMoreElements()) { ZipEntry e = en.nextElement(); if (e.getName().matches("xl/worksheets/sheet\\d+\\.xml")) names.add(e.getName()); }
                names.sort((a, b) -> {
                    int na = sheetNo(a), nb = sheetNo(b);
                    return Integer.compare(na, nb);
                });
                if (!names.isEmpty()) sheet = zip.getEntry(names.get(0));
            }
            if (sheet == null) throw new IllegalStateException("XLSX 中没有工作表");
            Document d = Jsoup.parse(readAll(zip, sheet), "", Parser.xmlParser());
            List<List<String>> rows = new ArrayList<>();
            for (Element row : d.select("row")) {
                List<String> cells = new ArrayList<>();
                int nextCol = 0;
                for (Element c : row.select("c")) {
                    String ref = c.attr("r");
                    int col = ref.isEmpty() ? nextCol : colIndex(ref);
                    while (cells.size() < col && cells.size() < MAX_COLS) cells.add("");
                    String type = c.attr("t");
                    String val = "";
                    if ("s".equals(type)) {
                        String v = c.selectFirst("v") != null ? c.selectFirst("v").text() : "";
                        try { int idx = Integer.parseInt(v.trim()); val = idx >= 0 && idx < shared.size() ? shared.get(idx) : ""; } catch (Exception ignored) { }
                    } else if ("inlineStr".equals(type)) {
                        StringBuilder sb = new StringBuilder();
                        for (Element t : c.select("t")) sb.append(t.text());
                        val = sb.toString();
                    } else {
                        Element v = c.selectFirst("v");
                        val = v != null ? v.text() : "";
                    }
                    if (col < MAX_COLS) {
                        while (cells.size() <= col) cells.add("");
                        cells.set(col, val);
                    }
                    nextCol = col + 1;
                }
                rows.add(cells);
                if (rows.size() >= MAX_ROWS) break;
            }
            return rows;
        }
    }

    private static int sheetNo(String name) {
        try {
            String s = name.replaceAll("\\D+", "");
            return s.isEmpty() ? 0 : Integer.parseInt(s);
        } catch (Exception e) { return 0; }
    }

    private static ZipEntry findEntry(ZipFile zip, String name) {
        ZipEntry e = zip.getEntry(name);
        if (e != null) return e;
        Enumeration<? extends ZipEntry> en = zip.entries();
        while (en.hasMoreElements()) { ZipEntry x = en.nextElement(); if (x.getName().equalsIgnoreCase(name)) return x; }
        return null;
    }

    private static String readAll(ZipFile zip, ZipEntry e) throws Exception {
        try (InputStream in = zip.getInputStream(e)) {
            byte[] b = in.readAllBytes();
            return new String(b, StandardCharsets.UTF_8);
        }
    }

    /** "AB12" → 列索引 27。 */
    static int colIndex(String ref) {
        int col = 0;
        for (int i = 0; i < ref.length(); i++) {
            char c = Character.toUpperCase(ref.charAt(i));
            if (c >= 'A' && c <= 'Z') col = col * 26 + (c - 'A' + 1);
            else break;
        }
        return Math.max(0, col - 1);
    }
}
