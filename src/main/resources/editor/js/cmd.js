'use strict';
/* 格式命令分发：文字（局部/整段）、段落排版、结构操作、格式刷。 */
(function (G) {
  const U = G.util, R = G.Runs, S = U.style;

  function active() { return G.App.active(); }
  function node(doc) { return doc.nodes.get(doc.selected); }

  /** 当前是否有单段内的文字选区（非折叠） */
  function inlineSelection(doc) {
    const n = node(doc);
    if (!n || !G.isText(n)) return null;
    if (doc.multi && doc.multi.length > 1) return null;
    const el = G.Edit.leaf(n.id);
    if (!el || document.activeElement !== el) return null;
    const o = G.Edit.offsetsIn(el);
    if (!o || o.collapsed) return null;
    const len = R.runsLen(R.runsOf(n));
    if (o.end <= o.start || o.start >= len) return null;
    return { n, a: o.start, b: Math.min(o.end, len) };
  }
  function paraTargets(doc) {
    if (doc.multi && doc.multi.length > 1) {
      return doc.multi.map(id => doc.nodes.get(id)).filter(n => n && G.isText(n));
    }
    const n = node(doc);
    return n && G.isText(n) ? [n] : [];
  }

  function boldWeight(s) { const w = S.get(s || '', 'font-weight'); return w === 'bold' || w === 'bolder' || parseFloat(w) >= 600; }

  // ---------------- 块级（整段）样式 ----------------
  function setBlockStyle(doc, n, patch) {
    let style;
    if (patch === null) style = G.Model.resetStyleFor(doc, n);
    else style = S.setMany(n.style || '', patch);
    if (style === n.style) return false;
    n.style = style;
    return true;
  }
  function applyBlock(doc, nodes, patch) {
    G.Model.remember(doc);
    let any = false;
    nodes.forEach(n => {
      if (setBlockStyle(doc, n, patch)) {
        any = true;
        const el = G.Edit.leaf(n.id);
        if (el) {
          el.setAttribute('style', n.style);
          if (n.tag !== 'pre' && !/white-space/i.test(n.style)) el.style.whiteSpace = 'pre-wrap';
        }
      }
    });
    if (any) { G.Model.changed(doc, 'structure'); G.Inspector.render(); refreshInlineState(doc); }
    return any;
  }
  function refreshInlineState(doc) { G.Edit.refreshSelectionInfo(doc); }

  // ---------------- 内联（局部）样式 ----------------
  function applyInline(doc, n, a, b, fn) {
    const runs = R.runsOf(n);
    const next = fn(runs, a, b);
    G.Model.remember(doc);
    R.setRuns(n, next);
    const el = G.Render.redrawLeaf(doc, n, 'edit');
    if (el) G.Edit.focusLeaf(doc, n, a, b);
    G.Model.changed(doc, 'text');
    G.Edit.refreshSelectionInfo(doc);
    if (G.Inspector) G.Inspector.updateInlineButtons();
  }

  const INLINE_KINDS = { bold: 1, italic: 1, underline: 1, strike: 1 };
  const INLINE_PROPS = { color: 'color', bgcolor: 'background-color', fontSize: 'font-size', fontFamily: 'font-family', letterSpacing: 'letter-spacing' };

  function normalizePx(v) {
    if (v == null || v === '') return '';
    if (typeof v === 'number') return v + 'px';
    const s = String(v).trim();
    if (/^-?[\d.]+$/.test(s)) return s + 'px';
    return s;
  }

  /** 主分发。arg 为字符串/数字/对象/undefined。返回结果可能被调用方使用。 */
  function run(name, arg) {
    const doc = active();
    if (!doc) return;
    const n = node(doc);
    const sel = inlineSelection(doc);

    switch (name) {
      // ---------- 内联/块级文字样式 ----------
      case 'bold': case 'italic': case 'underline': case 'strike': {
        if (sel) { applyInline(doc, sel.n, sel.a, sel.b, (runs, a, b) => R.toggleKind(runs, a, b, name)); return; }
        const targets = paraTargets(doc);
        if (!targets.length) return;
        G.Model.remember(doc);
        let any = false;
        targets.forEach(t => {
          const st = t.style || '';
          if (name === 'bold') { any = setBlockStyle(doc, t, { 'font-weight': boldWeight(st) ? '400' : '700' }) || any; }
          else if (name === 'italic') { const on = /italic|oblique/.test(S.get(st, 'font-style')); any = setBlockStyle(doc, t, { 'font-style': on ? '' : 'italic' }) || any; }
          else if (name === 'underline') { any = setBlockStyle(doc, t, { 'text-decoration': /underline/.test(S.get(st, 'text-decoration')) ? '' : 'underline' }) || any; }
          else if (name === 'strike') { any = setBlockStyle(doc, t, { 'text-decoration': /line-through/.test(S.get(st, 'text-decoration')) ? '' : 'line-through' }) || any; }
          if (any) { const el = G.Edit.leaf(t.id); if (el) { el.setAttribute('style', t.style); if (t.tag !== 'pre' && !/white-space/i.test(t.style)) el.style.whiteSpace = 'pre-wrap'; } }
        });
        if (any) { G.Model.changed(doc, 'structure'); G.Inspector.render(); }
        return;
      }
      case 'color': case 'bgcolor': case 'fontSize': case 'fontFamily': case 'letterSpacing': {
        let value = arg;
        if (name === 'fontSize') { const num = parseFloat(arg); value = isNaN(num) ? '' : Math.max(8, Math.min(96, Math.round(num))) + 'px'; }
        if (name === 'letterSpacing') value = arg === '' || arg == null ? '' : normalizePx(arg);
        if (name === 'color' || name === 'bgcolor') {
          if (arg === '' || arg === null || arg === undefined || arg === 'transparent' || arg === 'none') value = '';
        }
        const prop = INLINE_PROPS[name];
        if (sel) { applyInline(doc, sel.n, sel.a, sel.b, (runs, a, b) => R.setProp(runs, a, b, prop, value)); return; }
        const targets = paraTargets(doc);
        if (!targets.length) return;
        const patch = {}; patch[prop] = value === '' ? null : value;
        applyBlock(doc, targets, patch);
        return;
      }
      case 'link': {
        const href = arg || '';
        if (sel) { applyInline(doc, sel.n, sel.a, sel.b, (runs, a, b) => R.setLink(runs, a, b, href)); return; }
        const targets = paraTargets(doc);
        if (!targets.length) return;
        G.Model.remember(doc);
        targets.forEach(t => {
          const runs = R.runsOf(t);
          R.setRuns(t, R.setLink(runs, 0, R.runsLen(runs), href));
          G.Render.redrawLeaf(doc, t, 'edit');
        });
        G.Model.changed(doc, 'text'); G.Inspector.render();
        return;
      }
      case 'unlink': {
        if (sel) { applyInline(doc, sel.n, sel.a, sel.b, (runs, a, b) => R.setLink(runs, a, b, '')); return; }
        const targets = paraTargets(doc);
        if (!targets.length) return;
        G.Model.remember(doc);
        targets.forEach(t => {
          const runs = R.runsOf(t);
          R.setRuns(t, R.setLink(runs, 0, R.runsLen(runs), ''));
          G.Render.redrawLeaf(doc, t, 'edit');
        });
        G.Model.changed(doc, 'text'); G.Inspector.render();
        return;
      }
      case 'clearFormat': {
        if (sel) { applyInline(doc, sel.n, sel.a, sel.b, (runs, a, b) => R.clearFormat(runs, a, b)); return; }
        const targets = paraTargets(doc);
        if (!targets.length) return;
        G.Model.remember(doc);
        targets.forEach(t => {
          R.setRuns(t, R.clearFormat(R.runsOf(t), 0, Infinity));
          const stripped = S.remove(t.style || '', ['color', 'background-color', 'font-weight', 'font-style', 'text-decoration', 'font-size', 'font-family', 'letter-spacing']);
          t.style = stripped;
          const el = G.Edit.leaf(t.id);
          if (el) { el.setAttribute('style', stripped); if (t.tag !== 'pre' && !/white-space/i.test(stripped)) el.style.whiteSpace = 'pre-wrap'; }
        });
        G.Model.changed(doc, 'structure'); G.Inspector.render();
        return;
      }
      // ---------- 段落排版 ----------
      case 'align': {
        const v = ['left', 'center', 'right', 'justify'].indexOf(arg) >= 0 ? arg : 'left';
        const patch = { 'text-align': v };
        if (v !== 'left') patch['text-indent'] = null;
        applyBlock(doc, paraTargets(doc), patch);
        return;
      }
      case 'indentFirst': {
        const targets = paraTargets(doc);
        if (!targets.length) return;
        const on = arg === true || (arg !== false && S.get(targets[0].style || '', 'text-indent') !== '2em');
        applyBlock(doc, targets, on ? { 'text-indent': '2em', 'text-align': 'left' } : { 'text-indent': '0' });
        return;
      }
      case 'indentLeft': applyBlock(doc, paraTargets(doc), { 'padding-left': arg === '' || arg == null ? null : Math.max(0, Math.min(200, +arg)) + 'px' }); return;
      case 'indentRight': applyBlock(doc, paraTargets(doc), { 'padding-right': arg === '' || arg == null ? null : Math.max(0, Math.min(200, +arg)) + 'px' }); return;
      case 'lineHeight': applyBlock(doc, paraTargets(doc), { 'line-height': arg === '' || arg == null ? null : String(arg) }); return;
      case 'marginTop': applyBlock(doc, paraTargets(doc), { 'margin-top': arg === '' || arg == null ? null : Math.max(0, Math.min(200, +arg)) + 'px' }); return;
      case 'marginBottom': applyBlock(doc, paraTargets(doc), { 'margin-bottom': arg === '' || arg == null ? null : Math.max(0, Math.min(200, +arg)) + 'px' }); return;
      case 'styleReset': { const targets = paraTargets(doc); if (targets.length) applyBlock(doc, targets, null); return; }
      // ---------- 段落结构 ----------
      case 'moveUp': moveSelection(doc, -1, arg); return;
      case 'moveDown': moveSelection(doc, 1, arg); return;
      case 'mergePrev': {
        const t = node(doc); if (!t || !G.isText(t)) return;
        const prev = G.Edit.prevBlockLeaf(doc, t);
        if (!prev) { U.toast('上方没有可合并的正文段落'); return; }
        G.Model.remember(doc);
        const pr = R.runsOf(prev), nr = R.runsOf(t), cut = R.runsLen(pr);
        R.setRuns(prev, pr.concat(nr));
        G.Edit.removeFromTree(doc, t);
        doc.selected = prev.id; doc.multi = [];
        G.Render.renderAll(doc); G.Edit.focusLeaf(doc, prev, cut, cut); G.Model.changed(doc, 'structure');
        return;
      }
      case 'mergeNext': {
        const t = node(doc); if (!t || !G.isText(t)) return;
        const next = G.Edit.nextBlockLeaf(doc, t);
        if (!next) { U.toast('下方没有可合并的正文段落'); return; }
        G.Model.remember(doc);
        const nr = R.runsOf(t), xr = R.runsOf(next), cut = R.runsLen(nr);
        R.setRuns(t, nr.concat(xr));
        G.Edit.removeFromTree(doc, next);
        doc.selected = t.id; doc.multi = [];
        G.Render.renderAll(doc); G.Edit.focusLeaf(doc, t, cut, cut); G.Model.changed(doc, 'structure');
        return;
      }
      case 'splitAtCaret': {
        const t = node(doc); if (!t || !G.isText(t)) return;
        const el = G.Edit.leaf(t.id);
        if (!el) return;
        if (document.activeElement !== el) { G.Edit.focusLeaf(doc, t, R.runsLen(R.runsOf(t)), R.runsLen(R.runsOf(t))); return; }
        if (!G.Edit.splitParagraph(doc, el)) U.toast('当前类型不支持拆分');
        return;
      }
      case 'removeNode': removeNode(doc); return;
      case 'addText': addText(doc); return;
      case 'addTextBefore': addTextBefore(doc); return;
      case 'addImage': G.Images.requestInsert(doc, null); return;
      case 'addImageAfter': G.Images.requestInsert(doc, doc.selected || ''); return;
      case 'replaceImage': if (G.isImage(n)) G.Images.requestReplace(doc, n); return;
      case 'undo': G.Model.undo(doc); return;
      case 'redo': G.Model.redo(doc); return;
      case 'formatPainter': painterClick(doc); return;
      default:
        if (G.Images && G.Images.command && G.Images.command(doc, name, arg)) return;
        if (G.Tables && G.Tables.command && G.Tables.command(doc, name, arg)) return;
        if (G.Chapters && G.Chapters.command && G.Chapters.command(doc, name, arg)) return;
        console.warn('unknown command', name);
    }
  }

  // 通过注册表扩展的模块命令
  const extra = {};
  function register(name, fn) { extra[name] = fn; }
  const baseRun = run;
  function run2(name, arg) {
    if (extra[name]) return extra[name](active(), arg);
    return baseRun(name, arg);
  }

  function moveSelection(doc, delta, targetId) {
    const id = typeof targetId === 'string' && targetId ? targetId : doc.selected;
    const n = G.Model.blockFor(doc, id);
    if (!n) return;
    const chapter = doc.chapters[doc.chapOf.get(id)];
    if (!chapter || chapter.tag === 'cover') { U.toast('题图不支持移动'); return; }
    const kids = chapter.kids;
    const j = kids.indexOf(n);
    if (j < 0 || !kids[j + delta]) return;
    G.Model.remember(doc);
    kids.splice(j, 1); kids.splice(j + delta, 0, n);
    G.Render.renderAll(doc);
    G.reveal(id);
    G.Model.changed(doc, 'structure');
  }

  function removeNode(doc) {
    const n = node(doc);
    if (!n || !(G.isText(n) || G.isImage(n) || n.tag === 'hr')) return;
    const chapter = G.Model.chapterOf(doc, n.id);
    if (chapter && chapter.tag === 'cover') { G.Images.requestReplace(doc, n); return; }
    G.Model.remember(doc);
    let child = n, parent = doc.ancestors.get(n.id);
    while (parent) {
      if (parent.kids) {
        const i = parent.kids.indexOf(child);
        if (i >= 0) parent.kids.splice(i, 1);
      }
      if (parent.name) break;
      // 双图/多图并排中移除一张：剩余图片恢复通栏
      if (parent.style && parent.style.indexOf('align-items:flex-start') >= 0 && parent.kids.length === 1) {
        const cell = parent.kids[0];
        const remaining = (cell && cell.kids && cell.kids.length === 1) ? cell.kids[0] : cell;
        const st = (remaining && remaining.style) ? remaining.style : '';
        if (remaining && G.isImage(remaining) && /width:\s*100%/.test(st)) {
          parent.style = 'margin:22px 0 0;';
          parent.kids = [remaining];
        } else if (remaining) {
          // 左图右文：保留剩余列
          parent.kids = [remaining];
        }
      }
      if (parent.kids.length) break;
      child = parent; parent = doc.ancestors.get(child.id);
    }
    doc.selected = null; doc.multi = [];
    G.Render.renderAll(doc);
    U.toast((n.pic || n.remoteSrc ? '图片已移除' : n.tag === 'hr' ? '分割线已移除' : '段落已移除') + '，可用 Ctrl + Z 撤销。');
    G.Model.changed(doc, 'structure');
  }

  function placement(doc) {
    let i = doc.selected != null ? doc.chapOf.get(doc.selected) : G.App.activeChapter;
    if (i == null || i < 0 || i >= doc.chapters.length) i = G.App.activeChapter || 0;
    let ctx = doc.chapters[i];
    const block = doc.selected ? G.Model.blockFor(doc, doc.selected) : null;
    if (!ctx || ctx.tag === 'cover') {
      // 题图章节：插入到第一个非题图章节开头（没有则新建）
      const j = doc.chapters.findIndex(c => c.tag !== 'cover');
      if (j >= 0) { ctx = doc.chapters[j]; i = j; return { ctx, i, at: 0 }; }
      return { ctx: doc.chapters[0], i: 0, at: doc.chapters[0].kids ? doc.chapters[0].kids.length : 0 };
    }
    return { ctx, i, at: block ? ctx.kids.indexOf(block) + 1 : ctx.kids.length };
  }

  function newParagraph(doc, i, text, style) {
    const st = style !== undefined ? style : G.Model.defaultStyle(doc, i, node(doc));
    const p = { id: G.Model.newNodeId(doc, 'n'), tag: 'p', style: st || '', orig: st || '', text: text || '' };
    return p;
  }
  function addText(doc) {
    const { ctx, i, at } = placement(doc);
    const p = newParagraph(doc, i);
    G.Model.remember(doc);
    ctx.kids = ctx.kids || [];
    ctx.kids.splice(Math.max(0, Math.min(at, ctx.kids.length)), 0, p);
    doc.selected = p.id; doc.multi = [];
    G.Render.renderAll(doc);
    G.Edit.focusLeaf(doc, p, 0, 0);
    G.Model.changed(doc, 'structure');
  }
  function addTextBefore(doc) {
    const sel = doc.selected ? G.Model.blockFor(doc, doc.selected) : null;
    const chapter = doc.selected ? G.Model.chapterOf(doc, doc.selected) : null;
    if (!sel || !chapter || chapter.tag === 'cover') { addText(doc); return; }
    const idx = chapter.kids.indexOf(sel);
    const p = newParagraph(doc, doc.chapOf.get(doc.selected));
    G.Model.remember(doc);
    chapter.kids.splice(idx, 0, p);
    doc.selected = p.id; doc.multi = [];
    G.Render.renderAll(doc);
    G.Edit.focusLeaf(doc, p, 0, 0);
    G.Model.changed(doc, 'structure');
  }

  // ---------------- 格式刷 ----------------
  function painterClick(doc) {
    if (doc.painter && doc.painter.active) { doc.painter = null; U.toast('已取消格式刷'); G.Inspector.render(); return; }
    const n = node(doc);
    if (!n || !G.isText(n)) { U.toast('请先选中一段文字，再使用格式刷'); return; }
    const runs = R.runsOf(n);
    let dom = { style: '' };
    for (const r of runs) { if (r.text && r.text.trim()) { dom = { style: r.style || '' }; break; } }
    if (!dom.style && runs.length) dom = { style: runs[0].style || '' };
    doc.painter = { active: true, blockStyle: n.style || '', runStyle: dom.style || '' };
    U.toast('格式刷已就绪：点击另一个段落即可套用格式（Esc 取消）');
    G.Inspector.render();
  }
  function applyPainter(doc, target) {
    const p = doc.painter;
    if (!p || !p.active || !target || !G.isText(target)) return false;
    G.Model.remember(doc);
    target.style = p.blockStyle;
    if (p.runStyle || (target.runs && target.runs.length)) {
      const runs = R.runsOf(target).map(r => {
        if (!r.text) return r;
        const c = { text: r.text };
        if (p.runStyle) c.style = p.runStyle;
        return c;
      });
      R.setRuns(target, runs);
    }
    const el = G.Render.redrawLeaf(doc, target, 'edit');
    if (el) { el.setAttribute('style', target.style); if (target.tag !== 'pre' && !/white-space/i.test(target.style)) el.style.whiteSpace = 'pre-wrap'; }
    G.Model.changed(doc, 'structure');
    G.Inspector.render();
    return true;
  }

  G.Cmd = { run: run2, register, inlineSelection, paraTargets, applyBlock, applyInline, setBlockStyle, boldWeight, applyPainter, removeNode, addText, placement, painterClick };
})(window.G = window.G || {});
