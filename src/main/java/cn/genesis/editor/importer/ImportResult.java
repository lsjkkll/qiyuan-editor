package cn.genesis.editor.importer;

import cn.genesis.editor.model.ArticleDocument;
import cn.genesis.editor.model.AssetStore;
import cn.genesis.editor.model.ImportReport;

/** 一次导入的完整结果。 */
public class ImportResult {
    public ArticleDocument doc;
    public AssetStore assets;
    public ImportReport report;
    public String sourcePath;
}
