'use strict';
/* 可视化文字编辑：contenteditable 富文本、光标/选区偏移、分段/合段、粘贴/复制/剪切、输入法合成。 */
(function (G) {
  const U = G.util, R = G.Runs;

  function paper() { return G.$('paper'); }
  function cur() { return G.App.active(); }
  function leaf(id) { return id ? paper().querySelector('[data-key="' + String(id).replace(/["\\]/g, '\\$&') + '"]') : null; }

  // ---------------- 文本偏移 ----------------
  function nodeTextLen(node) {
    if (!node) return 0;
    if (node.nodeType === 3) return node.nodeValue.length;
    if (node.nodeType !== 1) return 0;
    const t = node.tagName;
    if (t === 'BR') return 1;
    if (t === 'IMG' || t === 'HR') return 0;
    let n = 0;
    for (let c = node.firstChild; c; c = c.nextSibling) n += nodeTextLen(c);
    return n;
  }
  function indexOfChild(parent, child) {
    let i = 0;
    for (let c = parent.firstChild; c; c = c.nextSibling, i++) if (c === child) return i;
    return -1;
  }
  function lengthBefore(el, container, offset) {
    if (container === el) {
      let n = 0, c = el.firstChild;
      for (let i = 0; i < offset && c; i++, c = c.nextSibling) n += nodeTextLen(c);
      return n;
    }
    if (!container || container.nodeType === 3) {
      const p = container.parentNode;
      if (!p || !el.contains(p) && p !== el) return 0;
      const idx = offset === container.nodeValue.length ? indexOfChild(p, container) + 1 : indexOfChild(p, container);
      return lengthBefore(el, p, idx) + (offset === container.nodeValue.length ? 0 : offset);
    }
    const p = container.parentNode;
    if (!p) return 0;
    if (p !== el && !el.contains(p)) return 0;
    let n = lengthBefore(el, p, indexOfChild(p, container));
    let c = container.firstChild;
    for (let i = 0; i < offset && c; i++, c = c.nextSibling) n += nodeTextLen(c);
    return n;
  }
  function offsetsIn(el) {
    const sel = getSelection();
    if (!sel || !sel.rangeCount) return null;
    const r = sel.getRangeAt(0);
    if (!el.contains(r.startContainer) && r.startContainer !== el) return null;
    if (!el.contains(r.endContainer) && r.endContainer !== el) return null;
    const start = lengthBefore(el, r.startContainer, r.startOffset);
    const end = lengthBefore(el, r.endContainer, r.endOffset);
    return { start, end, collapsed: start === end };
  }
  /** 字符偏移 → DOM 位置 [node, offset] */
  function pointAt(el, pos) {
    if (pos <= 0) return [el, 0];
    let acc = 0;
    const children = el.childNodes;
    for (let i = 0; i < children.length; i++) {
      const c = children[i];
      if (c.nodeType === 3) {
        const len = c.nodeValue.length;
        if (pos <= acc + len) return [c, pos - acc];
        acc += len;
      } else if (c.nodeType === 1) {
        if (c.tagName === 'BR') {
          if (pos === acc) return [el, i];
          if (pos === acc + 1) return [el, i + 1];
          acc += 1;
        } else if (c.tagName === 'IMG' || c.tagName === 'HR') {
          // 忽略
        } else {
          const len = nodeTextLen(c);
          if (pos <= acc + len) return pointAt(c, pos - acc);
          acc += len;
        }
      }
    }
    return [el, children.length];
  }
  function setSelection(el, start, end) {
    const sel = getSelection();
    if (!sel) return;
    const max = Math.max(0, nodeTextLen(el));
    start = Math.max(0, Math.min(max, start == null ? 0 : start));
    end = Math.max(start, Math.min(max, end == null ? start : end));
    try {
      const [sn, so] = pointAt(el, start);
      const [en, eo] = pointAt(el, end);
      const range = document.createRange();
      range.setStart(sn, so);
      range.setEnd(en, eo);
      sel.removeAllRanges();
      sel.addRange(range);
    } catch (e) { /* 忽略无效位置 */ }
  }
  function focusLeaf(doc, n, start, end) {
    const el = leaf(n.id);
    if (!el) return;
    try { el.focus({ preventScroll: true }); } catch (e) { el.focus(); }
    setSelection(el, start == null ? 0 : start, end == null ? (start == null ? 0 : start) : end);
    try { el.scrollIntoView({ block: 'nearest' }); } catch (e) { }
    refreshSelectionInfo(doc);
  }
  function caretOffsets() {
    const doc = cur();
    if (!doc || !doc.selected) return null;
    const el = leaf(doc.selected);
    if (!el || !G.isText(doc.nodes.get(doc.selected))) return null;
    if (document.activeElement !== el) return null;
    const o = offsetsIn(el);
    return o ? { start: o.start, end: o.end } : null;
  }
  function refreshSelectionInfo(doc) {
    doc = doc || cur();
    if (!doc) return;
    const el = document.activeElement;
    const key = el && el.dataset ? el.dataset.key : null;
    const n = key ? doc.nodes.get(key) : null;
    if (n && G.isText(n) && el === leaf(n.id) && doc.state.mode !== 'read') {
      const o = offsetsIn(el);
      if (o) {
        const runs = R.runsOf(n);
        doc.cursorText = { id: n.id, start: o.start, end: o.end, collapsed: o.collapsed, alignment: R.alignment(runs, o.start, o.end) };
      }
    } else doc.cursorText = null;
    if (G.Inspector) G.Inspector.updateInlineButtons();
  }

  // ---------------- 选区 / 多选 ----------------
  function selectableOrder(doc) {
    const list = [];
    doc.chapters.forEach(ch => G.Model.walk(ch, n => {
      if (doc.collapsed && doc.collapsed[ch.id]) return;
      if (G.isText(n) || G.isImage(n)) list.push(n.id);
    }));
    return list;
  }
  function choose(doc, id, opts) {
    opts = opts || {};
    doc = doc || cur();
    if (!doc || doc.state.mode === 'read') return;
    if (opts.shift && doc.selected && id && id !== doc.selected) {
      const order = selectableOrder(doc);
      const a = order.indexOf(doc.selected), b = order.indexOf(id);
      if (a >= 0 && b >= 0) {
        const [lo, hi] = a < b ? [a, b] : [b, a];
        doc.multi = order.slice(lo, hi + 1);
        doc.selected = id;
        doc.typing = null;
        markSelection();
        G.Inspector.render();
        return;
      }
    }
    if (id !== doc.selected || (doc.multi && doc.multi.length)) {
      doc.typing = null;
      doc.selected = id || null;
      doc.multi = [];
      markSelection();
      G.Inspector.render();
    }
  }
  function setMulti(doc, ids) {
    doc.multi = (ids || []).slice();
    if (ids && ids.length) doc.selected = ids[ids.length - 1]; else doc.selected = null;
    markSelection();
    G.Inspector.render();
  }
  function markSelection() {
    const doc = cur();
    if (!doc) return;
    const p = paper();
    p.querySelectorAll('.chosen').forEach(e => e.classList.remove('chosen'));
    p.querySelectorAll('.chosen-multi').forEach(e => e.classList.remove('chosen-multi'));
    if (doc.state.mode !== 'read') {
      const s = leaf(doc.selected);
      if (s) {
        if (doc.multi && doc.multi.length > 1) doc.multi.forEach(id => { const e = leaf(id); if (e) e.classList.add('chosen-multi'); });
        else s.classList.add('chosen');
      }
    }
    if (G.Panels) G.Panels.markGallerySelection();
  }

  // ---------------- 模型同步 ----------------
  function syncLeaf(doc, el) {
    const n = doc.nodes.get(el.dataset.key);
    if (!n || !G.isText(n)) return null;
    const runs = R.serializeDom(el);
    R.setRuns(n, runs);
    return n;
  }

  // ---------------- 粘贴 / 复制 / 剪切 ----------------
  function clipboardToRuns(html) {
    // 通过 Java 侧清洗转换剪贴板 HTML → 节点 → runs
    const res = G.Bridge.importFragment(html);
    if (!res || !Array.isArray(res.nodes)) return null;
    const out = [];
    let first = true;
    function addBlockSep() { if (!first) out.push({ text: '\n' }); first = false; }
    function walk(node, topLevel) {
      if (!node) return;
      if (G.isText(node)) {
        if (topLevel) addBlockSep();
        R.runsOf(node).forEach(r => out.push(r));
        return;
      }
      if (G.isImage(node)) return;
      if (node.tag === 'tr') {
        addBlockSep();
        (node.kids || []).forEach((c, i) => { if (i > 0) out.push({ text: '\t' }); if (G.isText(c)) R.runsOf(c).forEach(r => out.push(r)); });
        return;
      }
      if (G.isText(node) === false && node.kids && ['table', 'thead', 'tbody', 'tfoot'].indexOf(node.tag) >= 0) {
        node.kids.forEach(k => walk(k, topLevel));
        return;
      }
      (node.kids || []).forEach(k => walk(k, topLevel));
    }
    (res.nodes || []).forEach(n => walk(n, true));
    return R.mergeRuns(out);
  }

  function insertRunsAtCaret(doc, el, insertRuns) {
    const n = doc.nodes.get(el.dataset.key);
    const o = offsetsIn(el) || { start: R.runsLen(R.runsOf(n)), end: R.runsLen(R.runsOf(n)) };
    const runs = R.runsOf(n);
    G.Model.remember(doc);
    const merged = R.spliceRuns(runs, o.start, o.end, insertRuns);
    R.setRuns(n, merged);
    redrawAndFocus(doc, n, o.start + R.runsLen(insertRuns));
    G.Model.changed(doc, 'text');
  }
  function redrawAndFocus(doc, n, caret) {
    const el = G.Render.redrawLeaf(doc, n, 'edit');
    if (el) focusLeaf(doc, n, caret, caret);
    G.Edit.markSelection();
  }

  async function onPaste(doc, e) {
    const el = e.target.closest ? e.target.closest('[data-key]') : null;
    if (!el) return;
    if (doc.state.mode === 'read') { e.preventDefault(); return; }
    const n = doc.nodes.get(el.dataset.key);
    if (!n || !G.isText(n)) {
      // 图片选中状态粘贴 → 作为新图片
      if (G.isImage(n) || n === null) {
        const tgt = n && G.isImage(n) ? n.id : null;
        e.preventDefault();
        G.Bridge.pasteImageRequest(doc.docId, n && G.isImage(n) ? 'replace' : 'paste', tgt || '');
      }
      return;
    }
    e.preventDefault();
    const cd = e.clipboardData;
    if (!cd) return;
    const html = cd.getData('text/html') || '';
    const plain = (cd.getData('text/plain') || '').replace(/\r\n?/g, '\n');
    // 表格单元格内：制表符分隔数据 → 表格数据粘贴
    if ((n.tag === 'td' || n.tag === 'th') && /[\t\n]/.test(plain) && plain.trim()) {
      if (G.Tables && G.Tables.pasteTSV(doc, n, plain)) return;
    }
    if (e.shiftKey) { // Ctrl+Shift+V 纯文本
      insertRunsAtCaret(doc, el, [{ text: plain }]);
      return;
    }
    if (!html) {
      if (plain) insertRunsAtCaret(doc, el, plainOnlyRuns(doc, n, plain));
      return;
    }
    const mode = await U.choose('粘贴文字', '<p class="tip">检测到带格式的内容，请选择粘贴方式。</p>', [
      { value: 'format', label: '保留原格式', desc: '保留来源中的加粗、颜色、链接等样式', icon: 'type' },
      { value: 'match', label: '匹配当前段落格式', desc: '去掉来源格式，按当前段落的默认样式粘贴', icon: 'intro' },
      { value: 'plain', label: '仅粘贴纯文本', desc: '只粘贴文字，沿用光标所在位置的文字样式', icon: 'textPlus' }
    ]);
    if (!mode) return;
    if (mode === 'plain') { insertRunsAtCaret(doc, el, plainOnlyRuns(doc, n, plain)); return; }
    if (mode === 'match') { insertRunsAtCaret(doc, el, [{ text: plain }]); return; }
    // 保留原格式
    let runs = clipboardToRuns(html);
    if (!runs || !runs.length) runs = [{ text: plain }];
    insertRunsAtCaret(doc, el, runs);
  }
  function plainOnlyRuns(doc, n, plain) {
    // 沿用光标处文字样式（b/i/u/颜色等），不继承链接
    const o = offsetsIn(leaf(n.id));
    const runs = R.runsOf(n);
    let pos = o ? o.start : 0;
    let style = null;
    let acc = 0;
    for (const r of runs) {
      const len = (r.text || '').length;
      if (pos >= acc && pos <= acc + len) { style = r.style || null; break; }
      acc += len;
    }
    if (!style && runs.length) style = runs[runs.length - 1].style || null;
    if (!plain) return [];
    const out = { text: plain };
    if (style) out.style = style;
    return [out];
  }

  function onCopyCut(doc, e, isCut) {
    const el = e.target.closest ? e.target.closest('[data-key]') : null;
    if (!el || doc.state.mode === 'read') return;
    const n = doc.nodes.get(el.dataset.key);
    if (!n || !G.isText(n)) return;
    if (document.activeElement !== el) return;
    const o = offsetsIn(el);
    if (!o) return;
    e.preventDefault();
    if (o.collapsed) return;
    const runs = R.runsOf(n);
    const part = R.sliceRuns(runs, o.start, o.end);
    const html = '<span>' + R.runsToHtml(part) + '</span>';
    G.Bridge.copyHtmlToClipboard(html, R.plain(part));
    if (isCut) {
      G.Model.remember(doc);
      R.setRuns(n, R.spliceRuns(runs, o.start, o.end, []));
      redrawAndFocus(doc, n, o.start);
      G.Model.changed(doc, 'text');
    }
  }

  // ---------------- 段落操作 ----------------
  function canSplitTag(tag) { return ['td', 'th', 'li'].indexOf(tag) < 0; }
  function splitParagraph(doc, el, atOffset) {
    const n = doc.nodes.get(el.dataset.key);
    if (!n || !G.isText(n) || !canSplitTag(n.tag)) return false;
    const o = offsetsIn(el) || (atOffset != null ? { start: atOffset, end: atOffset } : { start: R.runsLen(R.runsOf(n)), end: R.runsLen(R.runsOf(n)) });
    if (atOffset != null) { o.start = atOffset; o.end = atOffset; }
    const runs = R.runsOf(n);
    const len = R.runsLen(runs);
    const start = Math.max(0, Math.min(len, o.start)), end = Math.max(start, Math.min(len, o.end));
    const left = R.sliceRuns(runs, 0, start);
    const right = R.sliceRuns(runs, end, len);
    G.Model.remember(doc);
    R.setRuns(n, left);
    const chapIdx = doc.chapOf.get(n.id);
    // 段中分段：新段沿用当前段样式；在段尾回车：新段使用正文默认样式（除非当前段是带首行缩进的普通正文）
    const atEnd = start >= len;
    const style = (!atEnd || (n.style && n.style.indexOf('text-indent') >= 0)) ? (n.style || G.Model.defaultStyle(doc, chapIdx, n)) : G.Model.defaultStyle(doc, chapIdx, n);
    const p2 = { id: G.Model.newNodeId(doc, 'n'), tag: 'p', style: style || '', orig: style || '', text: '' };
    R.setRuns(p2, right);
    if (p2.runs) delete p2.text;
    insertAfterBlock(doc, n, p2);
    G.Render.renderAll(doc);
    focusLeaf(doc, p2, 0, 0);
    G.Model.changed(doc, 'structure');
    return true;
  }
  function insertAfterBlock(doc, n, newNode) {
    const chapter = doc.chapters[doc.chapOf.get(n.id)];
    const block = G.Model.blockFor(doc, n.id);
    const kids = chapter.kids;
    let idx = kids.indexOf(block);
    if (idx < 0) {
      // 段落位于 cover 之外的非章节结构中，挂到章节末尾
      kids.push(newNode);
    } else {
      kids.splice(idx + 1, 0, newNode);
    }
  }
  function removeFromTree(doc, n) {
    let node = n;
    while (node) {
      const parent = doc.ancestors.get(node.id);
      if (!parent || !parent.kids) break;
      const i = parent.kids.indexOf(node);
      if (i >= 0) parent.kids.splice(i, 1);
      if (parent.name) break; // 章节根保留
      if (parent.kids.length) break;
      node = parent;
    }
  }
  function prevBlockLeaf(doc, n) {
    const chapter = doc.chapters[doc.chapOf.get(n.id)];
    const block = G.Model.blockFor(doc, n.id);
    const kids = chapter.kids;
    const bi = kids.indexOf(block);
    if (bi <= 0) return null;
    let prev = kids[bi - 1];
    if (prev.tag === 'section' && (prev.kids || []).length === 1) prev = prev.kids[0];
    if (G.isText(prev) && prev.tag !== 'td' && prev.tag !== 'th') return prev;
    return null;
  }
  function nextBlockLeaf(doc, n) {
    const chapter = doc.chapters[doc.chapOf.get(n.id)];
    const block = G.Model.blockFor(doc, n.id);
    const kids = chapter.kids;
    const bi = kids.indexOf(block);
    if (bi < 0 || bi >= kids.length - 1) return null;
    let next = kids[bi + 1];
    if (next.tag === 'section' && (next.kids || []).length === 1) next = next.kids[0];
    if (G.isText(next) && next.tag !== 'td' && next.tag !== 'th') return next;
    return null;
  }
  function joinPrevious(doc, el) {
    const n = doc.nodes.get(el.dataset.key);
    if (!n || !G.isText(n)) return false;
    const block = G.Model.blockFor(doc, n.id);
    // 仅当 n 是块本身或块的唯一子节点时允许合并
    if (block !== n && !((block.kids || []).length === 1 && block.kids[0] === n)) return false;
    const prev = prevBlockLeaf(doc, n);
    if (!prev) return false;
    const nText = R.plain(R.runsOf(n));
    if (prev.style !== n.style && nText.length) return false;
    G.Model.remember(doc);
    const pr = R.runsOf(prev), nr = R.runsOf(n);
    const cut = R.runsLen(pr);
    R.setRuns(prev, pr.concat(nr));
    const parent = doc.ancestors.get(n.id);
    removeFromTree(doc, n);
    G.Render.renderAll(doc);
    focusLeaf(doc, prev, cut, cut);
    G.Model.changed(doc, 'structure');
    return true;
  }
  function joinNext(doc, el) {
    const n = doc.nodes.get(el.dataset.key);
    if (!n || !G.isText(n)) return false;
    const block = G.Model.blockFor(doc, n.id);
    if (block !== n && !((block.kids || []).length === 1 && block.kids[0] === n)) return false;
    const next = nextBlockLeaf(doc, n);
    if (!next) return false;
    G.Model.remember(doc);
    const nr = R.runsOf(n), xr = R.runsOf(next);
    const cut = R.runsLen(nr);
    R.setRuns(n, nr.concat(xr));
    removeFromTree(doc, next);
    G.Render.renderAll(doc);
    focusLeaf(doc, n, cut, cut);
    G.Model.changed(doc, 'structure');
    return true;
  }

  // ---------------- 事件绑定 ----------------
  function bind() {
    const p = paper();
    p.addEventListener('focusin', e => {
      const doc = cur();
      if (!doc) return;
      const t = e.target.closest('[data-key]');
      if (t && t.dataset.key) choose(doc, t.dataset.key);
    });
    p.addEventListener('click', e => {
      const doc = cur();
      if (!doc || doc.state.mode === 'read') return;
      const target = e.target.closest('[data-key]');
      if (target) {
        choose(doc, target.dataset.key, { shift: e.shiftKey });
        if (target.classList.contains('imgMissing') && G.Images) G.Images.onMissingClick(doc, target.dataset.key);
      } else if (!e.target.closest('button')) {
        choose(doc, null);
      }
    });
    p.addEventListener('mouseup', () => {
      const doc = cur();
      if (!doc || doc.state.mode === 'read') return;
      setTimeout(() => {
        const sel = getSelection();
        if (!sel || !sel.rangeCount) return;
        const r = sel.getRangeAt(0);
        if (r.collapsed) return;
        const sa = r.startContainer.nodeType === 1 ? r.startContainer : r.startContainer.parentElement;
        const ea = r.endContainer.nodeType === 1 ? r.endContainer : r.endContainer.parentElement;
        const sLeaf = sa && sa.closest ? sa.closest('[data-key]') : null;
        const eLeaf = ea && ea.closest ? ea.closest('[data-key]') : null;
        if (sLeaf && eLeaf && sLeaf !== eLeaf && p.contains(sLeaf) && p.contains(eLeaf)) {
          const ids = selectableOrder(doc);
          const a = ids.indexOf(sLeaf.dataset.key), b = ids.indexOf(eLeaf.dataset.key);
          if (a >= 0 && b >= 0) {
            const [lo, hi] = a < b ? [a, b] : [b, a];
            try { sel.removeAllRanges(); } catch (err) { }
            setMulti(doc, ids.slice(lo, hi + 1));
            U.toast('已选中 ' + doc.multi.length + ' 个内容块，可在右侧批量设置样式', false, 2600);
          }
        }
      }, 0);
    });
    document.addEventListener('selectionchange', () => {
      const doc = cur();
      if (!doc) return;
      refreshSelectionInfo(doc);
    });
    p.addEventListener('compositionstart', () => { const d = cur(); if (d) d.composing = true; });
    p.addEventListener('compositionend', () => {
      const doc = cur(); if (!doc) return;
      doc.composing = false;
      const el = document.activeElement && document.activeElement.closest ? document.activeElement.closest('[data-key]') : null;
      if (el && p.contains(el)) {
        const n = syncLeaf(doc, el);
        if (n) { doc.typing = null; G.Model.changed(doc, 'text'); }
      }
    });
    p.addEventListener('focusout', () => {
      const doc = cur();
      if (doc) { doc.composing = false; doc.typing = null; doc.cursorText = null; }
      if (G.Inspector) G.Inspector.updateInlineButtons();
    });
    p.addEventListener('input', e => {
      const doc = cur();
      if (!doc || doc.state.mode === 'read') return;
      const el = e.target.closest ? e.target.closest('[data-key]') : null;
      if (!el || !p.contains(el)) return;
      const n = syncLeaf(doc, el);
      if (!n) return;
      G.Model.changed(doc, 'text');
      if (doc.composing) return;
      if (G.Inspector && doc.selected === n.id && !doc.cursorText) G.Inspector.render();
    });
    p.addEventListener('beforeinput', e => {
      const doc = cur();
      if (!doc || doc.state.mode === 'read') return;
      const el = e.target.closest ? e.target.closest('[data-key]') : null;
      if (!el || !p.contains(el)) return;
      const n = doc.nodes.get(el.dataset.key);
      if (!n || !G.isText(n)) return;
      const it = e.inputType;
      if (it === 'historyUndo' || it === 'historyRedo') {
        e.preventDefault();
        if (it === 'historyUndo') G.Model.undo(doc); else G.Model.redo(doc);
        return;
      }
      if (it === 'insertParagraph') {
        if (e.isComposing) return;
        e.preventDefault();
        if (splitParagraph(doc, el)) return;
        return;
      }
      if (it === 'formatBold' || it === 'formatItalic' || it === 'formatUnderline' || it === 'formatStrikeThrough') {
        e.preventDefault();
        if (G.Cmd) G.Cmd.run({ bold: 'bold', formatBold: 'bold', formatItalic: 'italic', formatUnderline: 'underline', formatStrikeThrough: 'strike' }[it]);
        return;
      }
      if (it === 'insertFromPaste' || it === 'insertFromDrop' || it === 'insertFromYank') { e.preventDefault(); return; }
      if (!doc.composing && it !== 'insertCompositionText') G.Model.remember(doc, 'type:' + n.id);
    });
    p.addEventListener('paste', e => { const doc = cur(); if (doc) onPaste(doc, e); });
    p.addEventListener('copy', e => { const doc = cur(); if (doc) onCopyCut(doc, e, false); });
    p.addEventListener('cut', e => { const doc = cur(); if (doc) onCopyCut(doc, e, true); });
    p.addEventListener('keydown', e => {
      const doc = cur();
      if (!doc || doc.composing || e.isComposing || e.keyCode === 229) return;
      const el = e.target.closest ? e.target.closest('[data-key]') : null;
      if (!el || !p.contains(el)) return;
      const n = doc.nodes.get(el.dataset.key);
      if (!n || !G.isText(n)) return;
      const mod = (e.ctrlKey || e.metaKey) && !e.altKey;
      if (mod) {
        const k = (e.key || '').toLowerCase();
        const code = e.code || '';
        const KC = { z: 90, y: 89, b: 66, i: 73, u: 85 };
        const is = (ch) => k === ch || code === 'Key' + ch.toUpperCase() || (e.keyCode || e.which || 0) === KC[ch];
        if (is('z') || is('y')) { e.preventDefault(); if (is('y') || e.shiftKey) G.Model.redo(doc); else G.Model.undo(doc); return; }
        if (is('b')) { e.preventDefault(); G.Cmd.run('bold'); return; }
        if (is('i')) { e.preventDefault(); G.Cmd.run('italic'); return; }
        if (is('u')) { e.preventDefault(); G.Cmd.run('underline'); return; }
      }
      if (e.key === 'Enter' && !e.shiftKey && !e.ctrlKey && !e.altKey && !e.metaKey) {
        if (splitParagraph(doc, el)) e.preventDefault();
        return;
      }
      if (e.key === 'Backspace' && !e.shiftKey && !e.ctrlKey && !e.altKey && !e.metaKey) {
        const o = offsetsIn(el);
        if (o && o.collapsed && o.start === 0 && joinPrevious(doc, el)) e.preventDefault();
        return;
      }
      if (e.key === 'Delete' && !e.shiftKey && !e.ctrlKey && !e.altKey && !e.metaKey) {
        const o = offsetsIn(el);
        if (o && o.collapsed && o.start === nodeTextLen(el) && joinNext(doc, el)) e.preventDefault();
        return;
      }
      if (e.key === 'Tab') {
        e.preventDefault();
        return;
      }
    });
  }

  G.Edit = { paper, leaf, offsetsIn, setSelection, focusLeaf, caretOffsets, refreshSelectionInfo, choose, setMulti, markSelection, syncLeaf, insertRunsAtCaret, redrawAndFocus, splitParagraph, joinPrevious, joinNext, insertAfterBlock, removeFromTree, prevBlockLeaf, nextBlockLeaf, bind, selectableOrder, nodeTextLen };
})(window.G = window.G || {});
