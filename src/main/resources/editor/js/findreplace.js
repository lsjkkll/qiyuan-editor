'use strict';
/* 查找与替换：跨段落查找、高亮全部匹配（CSS Custom Highlight API，退化为选区定位）、单个替换、全部替换（单步撤销）。 */
(function (G) {
  const U = G.util, R = G.Runs, esc = G.esc;
  const st = { open: false, replaceMode: false, matches: [], idx: -1, caseSensitive: false };
  const HAS_HL = (function () { try { return !!(window.CSS && CSS.highlights && typeof Highlight === 'function'); } catch (e) { return false; } })();

  const el = id => document.getElementById(id);

  function doc() { return G.App.active(); }

  function collect(doc, q, cs) {
    const out = [];
    if (!q) return out;
    const needle = cs ? q : q.toLowerCase();
    const tpl = { id: '' };
    const visit = (n) => {
      if (G.isText(n)) {
        const text = R.plain(R.runsOf(n));
        const hay = cs ? text : text.toLowerCase();
        let from = 0;
        while (true) {
          const i = hay.indexOf(needle, from);
          if (i < 0) break;
          out.push({ id: n.id, start: i, end: i + q.length });
          from = i + Math.max(1, q.length);
        }
      } else if (n.kids) n.kids.forEach(visit);
    };
    (doc.chapters || []).forEach(ch => { if (ch.tag === 'cover') (ch.kids || []).forEach(visit); else visit(ch); });
    return out;
  }

  // ---------- DOM 高亮 ----------
  function textNodesOf(root) {
    const nodes = [];
    const w = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
    let n; while ((n = w.nextNode())) nodes.push(n);
    return nodes;
  }
  function locate(root, offset) {
    const nodes = textNodesOf(root);
    let acc = 0;
    for (const tn of nodes) {
      const len = tn.nodeValue.length;
      if (offset <= acc + len) return { node: tn, off: Math.max(0, offset - acc) };
      acc += len;
    }
    const last = nodes[nodes.length - 1];
    return last ? { node: last, off: last.nodeValue.length } : null;
  }
  function rangeFor(nodeId, a, b) {
    const leaf = G.Edit.leaf(nodeId);
    if (!leaf) return null;
    const p1 = locate(leaf, a), p2 = locate(leaf, b);
    if (!p1 || !p2) return null;
    try {
      const r = document.createRange();
      r.setStart(p1.node, p1.off);
      r.setEnd(p2.node, p2.off);
      return r;
    } catch (e) { return null; }
  }
  function clearHighlights() {
    if (!HAS_HL) return;
    try { CSS.highlights.delete('find-hit'); CSS.highlights.delete('find-cur'); } catch (e) { }
  }
  function paintHighlights() {
    const d = doc();
    if (!HAS_HL || !d || d.state.mode === 'read') { clearHighlights(); return; }
    const hits = [], cur = [];
    st.matches.forEach((m, i) => {
      const r = rangeFor(m.id, m.start, m.end);
      if (!r) return;
      if (i === st.idx) cur.push(r); else hits.push(r);
    });
    try {
      CSS.highlights.set('find-hit', new Highlight(...hits));
      CSS.highlights.set('find-cur', new Highlight(...cur));
    } catch (e) { }
  }

  function updateCount() {
    const c = el('findCount');
    if (!c) return;
    if (!st.matches.length) { c.textContent = el('findInput') && el('findInput').value ? '无匹配' : ''; c.classList.toggle('none', !!(el('findInput') && el('findInput').value)); }
    else { c.textContent = (st.idx + 1) + ' / ' + st.matches.length; c.classList.remove('none'); }
    const p = el('findPrev'), n = el('findNext'), r1 = el('replaceOne'), ra = el('replaceAll');
    [p, n].forEach(b => { if (b) b.disabled = !st.matches.length; });
    if (r1) r1.disabled = !st.matches.length;
    if (ra) ra.disabled = !st.matches.length;
  }

  function refresh(keepIdx) {
    const d = doc();
    const q = el('findInput') ? el('findInput').value : '';
    st.matches = d ? collect(d, q, st.caseSensitive) : [];
    if (keepIdx && st.idx >= 0) st.idx = Math.min(st.idx, st.matches.length - 1);
    else st.idx = st.matches.length ? 0 : -1;
    updateCount();
    paintHighlights();
  }

  function revealMatch(m, focusLeaf) {
    const d = doc();
    if (!d || !m) return;
    if (d.state.mode !== 'edit') { G.reveal(m.id); return; }
    const leaf = G.Edit.leaf(m.id);
    if (!leaf) return;
    const scroller = el('scroller');
    const lr = leaf.getBoundingClientRect(), sr = scroller.getBoundingClientRect();
    if (lr.top < sr.top + 80 || lr.bottom > sr.bottom - 60) scroller.scrollTop += lr.top - sr.top - scroller.clientHeight * 0.35;
    if (focusLeaf) G.Edit.focusLeaf(d, d.nodes.get(m.id), m.start, m.end);
  }

  function go(idx, focusLeaf) {
    if (!st.matches.length) return;
    st.idx = (idx + st.matches.length) % st.matches.length;
    updateCount();
    paintHighlights();
    revealMatch(st.matches[st.idx], focusLeaf);
  }
  function next() { go(st.idx + 1, false); }
  function prev() { go(st.idx - 1, false); }

  function replaceOne() {
    const d = doc();
    if (!d || st.idx < 0 || !st.matches.length) return;
    if (d.state.mode !== 'edit') G.App.setMode('edit');
    const m = st.matches[st.idx];
    const n = d.nodes.get(m.id);
    if (!n) return;
    const rep = el('replaceInput') ? el('replaceInput').value : '';
    G.Model.remember(d);
    const runs = R.runsOf(n);
    const styleAt = (function () { const rs = R.sliceRuns(runs, m.start, Math.min(m.end, m.start + 1)); return rs.length ? rs[0] : { text: '' }; })();
    const ins = rep ? [Object.assign({ text: rep }, styleAt.style ? { style: styleAt.style } : {}, styleAt.href ? { href: styleAt.href } : {})] : [];
    R.setRuns(n, R.spliceRuns(runs, m.start, m.end, ins));
    d.selected = n.id;
    G.Render.renderAll(d);
    G.Model.changed(d, 'text');
    const keep = st.idx;
    refresh(false);
    if (st.matches.length) go(Math.min(keep, st.matches.length - 1), false);
  }

  function replaceAll() {
    const d = doc();
    if (!d || !st.matches.length) return;
    if (d.state.mode !== 'edit') G.App.setMode('edit');
    const rep = el('replaceInput') ? el('replaceInput').value : '';
    const q = el('findInput').value;
    if (!q) return;
    G.Model.remember(d);
    // 逐叶子、从后往前替换
    const byLeaf = new Map();
    st.matches.forEach(m => { if (!byLeaf.has(m.id)) byLeaf.set(m.id, []); byLeaf.get(m.id).push(m); });
    let total = 0;
    byLeaf.forEach((list, id) => {
      const n = d.nodes.get(id);
      if (!n) return;
      let runs = R.runsOf(n);
      for (let i = list.length - 1; i >= 0; i--) {
        const m = list[i];
        const styleAt = R.sliceRuns(runs, m.start, Math.min(m.end, m.start + 1))[0];
        const ins = rep && styleAt ? [Object.assign({ text: rep }, styleAt.style ? { style: styleAt.style } : {}, styleAt.href ? { href: styleAt.href } : {})] : [];
        runs = R.spliceRuns(runs, m.start, m.end, ins);
        total++;
      }
      R.setRuns(n, runs);
    });
    G.Render.renderAll(d);
    G.Model.changed(d, 'text');
    U.toast('已替换 ' + total + ' 处' + (st.matches.length > 0 ? '（可 Ctrl+Z 撤销）' : ''));
    refresh(false);
    if (!st.matches.length) U.toast('已替换 ' + total + ' 处，无更多匹配', false, 2600);
  }

  function open(replaceMode) {
    const d = doc();
    if (!d) return;
    if (G.App.sourceOn && !G.Source.promptApplyBeforeLeave(() => open(replaceMode))) return;
    if (G.App.fullPreview) G.App.toggleFullPreview();
    if (d.state.mode === 'read') G.App.setMode('edit');
    st.open = true; st.replaceMode = !!replaceMode;
    const bar = el('findBar');
    bar.hidden = false;
    el('findReplaceRow').hidden = !replaceMode;
    const input = el('findInput');
    setTimeout(() => { input.focus(); input.select(); }, 20);
    refresh(false);
    if (st.matches.length) go(0, false);
  }

  function close() {
    st.open = false;
    const bar = el('findBar');
    if (bar) bar.hidden = true;
    clearHighlights();
    st.matches = []; st.idx = -1;
    const d = doc();
    if (d && d.state.mode === 'edit' && d.selected) { const leaf = G.Edit.leaf(d.selected); if (leaf) { try { leaf.focus({ preventScroll: true }); } catch (e) { } } }
  }

  let bound = false;
  function bind() {
    if (bound) return; bound = true;
    const input = el('findInput');
    input.addEventListener('input', () => { refresh(false); if (st.matches.length) go(0, false); });
    input.addEventListener('keydown', e => {
      if (e.isComposing || e.keyCode === 229) return;
      if (e.key === 'Enter') { e.preventDefault(); if (e.shiftKey) prev(); else next(); }
      else if (e.key === 'Escape') { e.preventDefault(); close(); }
    });
    el('replaceInput').addEventListener('keydown', e => {
      if (e.isComposing || e.keyCode === 229) return;
      if (e.key === 'Enter') { e.preventDefault(); replaceOne(); }
      else if (e.key === 'Escape') { e.preventDefault(); close(); }
    });
    el('findPrev').addEventListener('click', () => prev());
    el('findNext').addEventListener('click', () => next());
    el('findClose').addEventListener('click', () => close());
    el('findCase').addEventListener('change', () => { st.caseSensitive = el('findCase').checked; refresh(false); if (st.matches.length) go(0, false); });
    el('replaceOne').addEventListener('click', () => replaceOne());
    el('replaceAll').addEventListener('click', () => replaceAll());
  }

  G.Find = {
    open, close, bind, next, prev, replaceOne, replaceAll,
    isOpen: () => st.open,
    onModeChange() { if (st.open) setTimeout(paintHighlights, 60); },
    refreshIfOpen() { if (st.open) refresh(true); }
  };
})(window.G = window.G || {});
