'use strict';
/* Java 宿主桥接：window.__host（由 JavaFX 注入）。所有本地文件、剪贴板、资源操作均经由受限接口完成。 */
(function (G) {
  // 宿主对象在页面加载完成后才由 Java 注入，因此每次调用时动态获取
  function host() { return window.__host || null; }
  function call(name, args) {
    const raw = host();
    if (!raw || typeof raw[name] !== 'function') {
      console.warn('[bridge] host method unavailable: ' + name);
      return null;
    }
    const fn = raw[name];
    const a = args || [];
    try {
      // JavaFX 注入的 Java 方法代理不一定是标准 JS Function，优先 apply，失败时按参数个数直接调用
      if (typeof fn.apply === 'function') { try { return fn.apply(raw, a); } catch (e) { if (e instanceof TypeError) { /* 回退 */ } else throw e; } }
      switch (a.length) {
        case 0: return fn.call ? fn.call(raw) : fn();
        case 1: return fn(a[0]);
        case 2: return fn(a[0], a[1]);
        case 3: return fn(a[0], a[1], a[2]);
        case 4: return fn(a[0], a[1], a[2], a[3]);
        case 5: return fn(a[0], a[1], a[2], a[3], a[4]);
        case 6: return fn(a[0], a[1], a[2], a[3], a[4], a[5]);
        case 7: return fn(a[0], a[1], a[2], a[3], a[4], a[5], a[6]);
        case 8: return fn(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]);
        default: return fn.apply(raw, a);
      }
    } catch (e) {
      console.error('[bridge] ' + name + ' failed', e);
      return null;
    }
  }
  function jcall(name, args) {
    const s = call(name, args);
    if (s == null || s === '') return null;
    if (typeof s === 'object') return s;
    try { return JSON.parse(s); } catch (e) { console.warn('[bridge] bad json from ' + name, e); return null; }
  }

  let imageSeq = 0;
  function truthy(v) { return v === true || v === 'true'; }
  // 图片请求票据：每次请求生成唯一 job id，并记录发起时的目标节点与所在章节；
  // 宿主回调必须携带同一 job 与 target，页面据此丢弃过期、重复或归属不符的结果。
  function imageRequest(method, args, target) {
    const doc = G.App.docs.find(d => d.id === args[0]);
    if (!doc) return false;
    const id = 'img' + (++imageSeq);
    const pending = doc.imageJobs || (doc.imageJobs = new Map());
    pending.set(id, { target, node: doc.nodes.get(target), chapter: G.App.activeChapter });
    if (!truthy(call(method, args.concat(id)))) pending.delete(id);
    return true;
  }

  G.Bridge = {
    get available() { return !!host(); },
    has(name) { const raw = host(); return !!raw && typeof raw[name] === 'function'; },
    call, jcall,
    // --- 生命周期与状态 ---
    ready() { call('ready'); },
    log(level, msg) { call('log', [String(level), String(msg)]); },
    docDirty(docId, kind) { call('docDirty', [docId, kind || 'structure']); },
    previewSync(payloadJson) { call('previewSync', [payloadJson]); },
    titleChanged(title, docId) { call('titleChanged', [title, docId || '']); },
    tabState(json) { call('tabState', [json]); },
    closedDoc(docId) { call('closedDoc', [docId]); },
    // --- 工程与文件 ---
    openFileDialog() { call('openFileDialog'); },
    openPath(path) { call('openPath', [path]); },
    saveDoc(docId, saveAs, id) { return call('saveDoc', [docId, !!saveAs, id == null ? '' : id]); },
    saveDocAs(docId) { return call('saveDoc', [docId, true, '']); },
    autosave(docId, docJson, stateJson, id) { return call('autosave', [docId, docJson, stateJson || '{}', id == null ? '' : id]); },
    uploadImportHtmlText(html, title) { return jcall('importHtmlText', [String(html), title || '粘贴的 HTML']); },
    importFragment(html) { return jcall('convertFragment', [String(html || '')]); },
    closeWindow() { call('closeWindow'); },
    confirmExit(keepDrafts) { call(keepDrafts ? 'confirmExitKeepDrafts' : 'confirmExit'); },
    exportSlimCopy(docId) { call('exportSlimCopy', [docId]); },
    toggleFullscreen() { call('toggleFullscreen'); },
    // --- 图片相关 ---
    requestImage(docId, action, targetId) { return imageRequest('requestImage', [docId, action, targetId || ''], targetId || ''); },
    requestInsertImages(docId, targetId) { return imageRequest('requestInsertImages', [docId, targetId || ''], targetId || ''); },
    pasteImageRequest(docId, action, targetId) { return imageRequest('pasteImageRequest', [docId, action || 'paste', targetId || ''], targetId || ''); },
    downloadRemoteImages(docId, srcListJson) { return imageRequest('downloadRemoteImages', [docId, srcListJson], ''); },
    relinkImage(docId, nodeId) { return imageRequest('relinkImage', [docId, nodeId], nodeId || ''); },
    saveImageAs(docId, assetId, suggestedName) { return jcall('saveImageAs', [docId, assetId, suggestedName || '图片']); },
    exportPictures(docId, listJson, fileName) { return jcall('exportPictures', [docId, listJson, fileName || '配图']); },
    cropAsset(docId, assetId, l, t, r, b, rot, op) { return jcall('cropAsset', [docId, assetId, l, t, r, b, rot, op || 'crop']); },
    compressAsset(docId, assetId, quality) { return jcall('compressAsset', [docId, assetId, quality]); },
    addAssetFromDataUrl(docId, dataUrl, name) { return jcall('addAssetFromDataUrl', [docId, dataUrl, name || '']); },
    // --- 导出 ---
    exportSingleHtml(docId, articleHtml, title, optsJson) { return jcall('exportSingleHtml', [docId, articleHtml, title, optsJson || '{}']); },
    exportHtmlFolder(docId, articleHtml, title, css, optsJson) { return jcall('exportHtmlFolder', [docId, articleHtml, title, css || '', optsJson || '{}']); },
    exportPasteKit(docId, articleHtml, title, plainText) { return jcall('exportPasteKit', [docId, articleHtml, title, plainText || '']); },
    exportLongImage(docId, optsJson) { return jcall('exportLongImage', [docId, optsJson || '{}']); },
    exportPdf(docId, optsJson) { return jcall('exportPdf', [docId, optsJson || '{}']); },
    copyWechat(docId, html, plain) { return jcall('copyWechat', [docId, html, plain || '']); },
    copyHtmlToClipboard(html, plain) { return jcall('copyHtmlToClipboard', [html, plain || '']); },
    copyText(text) { call('copyText', [String(text == null ? '' : text)]); },
    // --- 版本 / 素材库 / 模板 ---
    createVersion(docId, docJson, kind, note) { return jcall('createVersion', [docId, docJson, kind || 'manual', note || '']); },
    listVersions(docId) { return jcall('listVersions', [docId]); },
    readVersion(docId, versionId) { return jcall('readVersion', [docId, versionId]); },
    updateVersionNote(docId, versionId, mark, note) { return jcall('updateVersionNote', [docId, versionId, mark || '', note || '']); },
    deleteVersion(docId, versionId) { return jcall('deleteVersion', [docId, versionId]); },
    libraryList() { return jcall('libraryList', []) || []; },
    libraryAddImage(docId, assetId, name, category) { return jcall('libraryAddImage', [docId, assetId, name || '', category || '图片']); },
    libraryAddHtml(name, html, category) { return jcall('libraryAddHtml', [name, html, category || '模块']); },
    libraryAddDoc(docId, docJson, name, category) { return jcall('libraryAddDoc', [docId, docJson, name || '', category || '模块']); },
    libraryRemove(id) { return jcall('libraryRemove', [id]); },
    libraryGet(id) { return jcall('libraryGet', [id]); },
    templateList() { return jcall('templateList', []) || []; },
    templateGet(id) { return jcall('templateGet', [id]); },
    templateSave(payloadJson) { return jcall('templateSave', [payloadJson]); },
    templateDelete(id) { return jcall('templateDelete', [id]); },
    templateDuplicate(id) { return jcall('templateDuplicate', [id]); },
    templateExport(id) { return jcall('templateExport', [id]); },
    templateImport() { return jcall('templateImport', []); },
    templateCreateBlank(id) { return jcall('templateCreateBlank', [id]); },
    // --- AI 辅助 / 文本文件 ---
    exportTextFile(suggestedName, content, filterKind) { return jcall('exportTextFile', [suggestedName, content, filterKind || 'text']); },
    readTextFile(filterKind) { return jcall('readTextFile', [filterKind || 'text']); },
    readTableFile() { return jcall('readTableFile', []); },
    // --- 其他 ---
    showItemInFolder(path) { call('showItemInFolder', [path]); },
    openFolder(path) { call('openFolder', [path]); },
    getSettings() { return jcall('getSettings', []) || {}; },
    setSettings(json) { return jcall('setSettings', [json || '{}']); },
    getAppInfo() { return jcall('getAppInfo', []) || { version: '1.0.2' }; },
    checkUpdate(manual) { call('checkUpdate', [!!manual]); },
    isTestMode() { const r = call('isTestMode'); return r === true || r === 'true'; },
    openUrl(url) { call('openUrl', [String(url || '')]); },
    getRecents() { return jcall('getRecents', []) || []; },
    removeRecent(path) { return jcall('removeRecent', [path]); }
  };
})(window.G = window.G || {});
