'use strict';
/* 文档模型与多文档管理：节点索引、撤销重做（每文档独立）、序列化。 */
(function (G) {
  const M = { docs: [], activeId: null };

  function createDocFromModel(model, extra) {
    const doc = {
      id: model.docId,
      docId: model.docId,
      version: model.version || 1,
      title: model.title || '',
      bodyStyle: model.bodyStyle,
      exportCss: model.exportCss || '',
      chapters: model.chapters || [],
      assets: {},
      editorCss: '',
      meta: {},
      state: { paperWidth: 390, scrollY: 0, selectionId: null, mode: 'edit' },
      // runtime
      nodes: new Map(), ancestors: new Map(), chapOf: new Map(), photos: [], styleRefs: new Map(),
      before: [], after: [], typing: null,
      selected: null, multi: [], cursorText: null, findState: null,
      dirty: false, saveStatus: 'idle', collapsed: {}, loaded: true
    };
    if (model.bodyStyle === null) delete doc.bodyStyle;
    Object.assign(doc, extra || {});
    index(doc);
    return doc;
  }

  function createBlank() {
    const id = 'd' + Date.now().toString(36) + Math.floor(Math.random() * 1679616).toString(36);
    const model = {
      version: 1, docId: id, title: '未命名文章', exportCss: 'body{margin:0;background:#edf0f4}\nmain{max-width:680px;margin:auto;background:#fff;box-shadow:0 0 34px #21354a12}\nmain{overflow-wrap:anywhere}',
      chapters: [{ id: G.uid('n'), tag: 'section', name: '正文', style: '', kids: [{ id: G.uid('n'), tag: 'p', style: '', text: '' }] }]
    };
    return createDocFromModel(model, {});
  }

  function serialize(doc) {
    const m = { version: doc.version || 1, docId: doc.docId, title: doc.title || '', exportCss: doc.exportCss || '', chapters: doc.chapters || [] };
    if (doc.bodyStyle !== undefined && doc.bodyStyle !== null) m.bodyStyle = doc.bodyStyle;
    return JSON.stringify(m);
  }
  function modelObject(doc) {
    return JSON.parse(serialize(doc));
  }

  function walk(n, fn, parent) {
    if (!n) return;
    fn(n, parent || null);
    if (Array.isArray(n.kids)) for (const k of n.kids) walk(k, fn, n);
  }

  function index(doc) {
    doc.nodes = new Map(); doc.ancestors = new Map(); doc.chapOf = new Map(); doc.photos = []; doc.styleRefs = new Map();
    (doc.chapters || []).forEach((c, i) => walk(c, (n, p) => {
      doc.nodes.set(n.id, n);
      doc.ancestors.set(n.id, p);
      doc.chapOf.set(n.id, i);
      if (n.orig !== undefined) doc.styleRefs.set(n.id, n.orig);
      if (G.isImage(n)) doc.photos.push(n);
    }));
    if (doc.selected && !doc.nodes.has(doc.selected)) doc.selected = null;
    if (Array.isArray(doc.multi)) doc.multi = doc.multi.filter(id => doc.nodes.has(id));
  }

  function blockFor(doc, id) {
    let b = doc.nodes.get(id);
    if (!b) return null;
    const c = doc.chapters[doc.chapOf.get(id)];
    let p = doc.ancestors.get(b.id);
    while (p && p !== c) { b = p; p = doc.ancestors.get(b.id); }
    return b;
  }
  function chapterOf(doc, id) {
    const i = doc.chapOf.get(id);
    return i == null ? null : doc.chapters[i];
  }
  function assetUrl(doc, picId) { return 'genesis://asset/' + encodeURIComponent(doc.docId) + '/' + encodeURIComponent(picId); }
  function thumbUrl(doc, picId) { return 'genesis://thumb/' + encodeURIComponent(doc.docId) + '/' + encodeURIComponent(picId); }
  function assetMeta(doc, picId) { return (doc.assets && doc.assets[picId]) || null; }

  function defaultStyle(doc, chapIdx, n) {
    if (doc.bodyStyle && String(doc.bodyStyle).trim()) return doc.bodyStyle;
    return n ? (n.style || '') : '';
  }
  function resetStyleFor(doc, n) {
    if (n.orig !== undefined && n.orig !== null) return n.orig;
    const ref = doc.styleRefs.get(n.id);
    if (ref !== undefined) return ref;
    return defaultStyle(doc, doc.chapOf.get(n.id), n);
  }

  // ---------------- 撤销 / 重做 ----------------
  function snapshot(doc) {
    return {
      model: { title: doc.title, bodyStyle: doc.bodyStyle, exportCss: doc.exportCss, chapters: G.copy(doc.chapters) },
      selected: doc.selected, multi: (doc.multi || []).slice(), y: G.scrollY(), caret: G.Edit ? G.Edit.caretOffsets() : null, ts: Date.now()
    };
  }
  /** 在修改前调用；同一 key 的连续输入在 1.1 秒内合并为一步。 */
  function remember(doc, key) {
    const time = Date.now();
    if (!key || !doc.typing || doc.typing.key !== key || time - doc.typing.time > 1100) {
      doc.before.push(snapshot(doc));
      if (doc.before.length > 120) doc.before.shift();
    }
    doc.typing = key ? { key, time } : null;
    doc.after = [];
  }
  function applySnapshot(doc, item) {
    if (!item) return;
    doc.title = item.model.title;
    if (item.model.bodyStyle === undefined) delete doc.bodyStyle; else doc.bodyStyle = item.model.bodyStyle;
    if (item.model.exportCss !== undefined) doc.exportCss = item.model.exportCss;
    doc.chapters = item.model.chapters;
    doc.selected = item.selected;
    doc.multi = (item.multi || []).slice();
    index(doc);
  }
  function undo(doc) {
    if (!doc.before.length) return false;
    doc.typing = null;
    doc.after.push(snapshot(doc));
    const item = doc.before.pop();
    applySnapshot(doc, item);
    afterHistory(doc, item);
    return true;
  }
  function redo(doc) {
    if (!doc.after.length) return false;
    doc.typing = null;
    doc.before.push(snapshot(doc));
    const item = doc.after.pop();
    applySnapshot(doc, item);
    afterHistory(doc, item);
    return true;
  }
  function afterHistory(doc, item) {
    G.Render.renderAll(doc, { keepSelection: true });
    G.scrollTo(item.y == null ? 0 : item.y);
    if (item.caret && doc.selected && G.isText(doc.nodes.get(doc.selected))) {
      const n = doc.nodes.get(doc.selected);
      G.Edit.focusLeaf(doc, n, item.caret.start, item.caret.end);
    }
    changed(doc, 'history');
  }

  /** 通知界面：文档已修改。 */
  function changed(doc, kind) {
    if (doc.loaded) doc.dirty = true;
    G.App.onDocChanged(doc, kind || 'structure');
  }

  /** 生成全局唯一节点 id（保证不与现有冲突）。 */
  function newNodeId(doc, prefix) {
    let id;
    do { id = G.uid(prefix || 'n'); } while (doc.nodes.has(id));
    return id;
  }

  G.Model = Object.assign(M, { createDocFromModel, createBlank, serialize, modelObject, walk, index, blockFor, chapterOf, assetUrl, thumbUrl, assetMeta, defaultStyle, resetStyleFor, snapshot, remember, undo, redo, changed, newNodeId });
})(window.G = window.G || {});
