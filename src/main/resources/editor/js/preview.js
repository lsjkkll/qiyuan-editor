'use strict';
/* 双栏模式的只读手机预览（运行在独立 iframe 中，通过 postMessage 接收文档）。
 * 与编辑区完全隔离：不加载编辑脚本、不显示任何编辑辅助框。 */
(function () {
  const G = window.G;
  const esc = G.esc;
  const WHITELIST = { section: 1, div: 1, article: 1, p: 1, h1: 1, h2: 1, h3: 1, h4: 1, h5: 1, h6: 1, ul: 1, ol: 1, li: 1, blockquote: 1, figure: 1, figcaption: 1, table: 1, thead: 1, tbody: 1, tfoot: 1, tr: 1, td: 1, th: 1, pre: 1, hr: 1, colgroup: 1, col: 1 };
  const main = document.getElementById('pvMain');
  const paper = document.getElementById('pvPaper');
  const cssEl = document.getElementById('pvArticleCss');
  const scroller = document.getElementById('pvScroll');
  let cur = null; // {docId}
  let lastRatio = 0;
  let internalScroll = false;

  function safeTag(tag) {
    const t = String(tag || '').toLowerCase();
    if (t === 'cover') return 'section';
    return WHITELIST[t] ? t : 'div';
  }
  function isMissing(doc, n) {
    if (n.remoteSrc) return true;
    if (n.missing === true) return true;
    if (n.pic && !(doc.assets && doc.assets[n.pic])) return true;
    return false;
  }
  function assetUrl(docId, pic) { return 'genesis://asset/' + encodeURIComponent(docId) + '/' + encodeURIComponent(pic); }

  function build(doc, docId, n) {
    if (n.tag === 'cover') {
      const frag = document.createDocumentFragment();
      (n.kids || []).forEach(k => frag.appendChild(build(doc, docId, k)));
      return frag;
    }
    const isText = n && (typeof n.text === 'string' || Array.isArray(n.runs));
    const isImg = n && (typeof n.pic === 'string' || typeof n.remoteSrc === 'string' || n.missing === true);
    if (isImg) {
      if (isMissing(doc, n)) {
        const ph = document.createElement('span');
        ph.className = 'imgMissing';
        ph.setAttribute('style', n.style || 'display:block;');
        ph.innerHTML = '<b>' + (n.remoteSrc ? '网络图片待下载' : '图片缺失') + '</b>';
        return ph;
      }
      const img = document.createElement('img');
      if (n.style) img.setAttribute('style', n.style);
      if (n.attrs) {
        if (n.attrs['class']) img.setAttribute('class', n.attrs['class']);
        if (n.attrs.title) img.setAttribute('title', n.attrs.title);
      }
      img.src = assetUrl(docId, n.pic);
      img.alt = n.alt || '';
      return img;
    }
    const tag = safeTag(n.tag);
    const e = document.createElement(tag);
    if (n.style) e.setAttribute('style', n.style);
    if (n.attrs) {
      if (n.attrs['class']) e.setAttribute('class', n.attrs['class']);
      if (n.attrs.colspan) e.setAttribute('colspan', String(n.attrs.colspan));
      if (n.attrs.rowspan) e.setAttribute('rowspan', String(n.attrs.rowspan));
      if (n.attrs.title) e.setAttribute('title', n.attrs.title);
    }
    if (isText) {
      const runs = G.Runs.runsOf(n);
      G.Runs.runsToDom(e, runs, false);
      return e;
    }
    if (tag === 'hr' || tag === 'col') return e;
    (n.kids || []).forEach(k => e.appendChild(build(doc, docId, k)));
    return e;
  }

  function renderDoc(msg) {
    cur = { docId: msg.docId, doc: msg.doc };
    if (msg.width) paper.style.setProperty('--pw', msg.width + 'px');
    cssEl.textContent = msg.css || '';
    const frag = document.createDocumentFragment();
    (msg.doc.chapters || []).forEach(ch => {
      if (ch.tag === 'cover') (ch.kids || []).forEach(k => { const ke = build(msg.doc, msg.docId, k); if (ke.nodeType === 1) ke.dataset.pvchap = '1'; frag.appendChild(ke); });
      else if ((ch.kids || []).length) frag.appendChild(build(msg.doc, msg.docId, ch));
    });
    main.innerHTML = '';
    main.appendChild(frag);
    // 保持滚动比例
    requestAnimationFrame(() => {
      const max = Math.max(0, scroller.scrollHeight - scroller.clientHeight);
      internalScroll = true;
      scroller.scrollTop = max * lastRatio;
      setTimeout(() => { internalScroll = false; }, 50);
    });
  }

  function patchLeaf(msg) {
    if (!cur) return;
    const el = main.querySelector('[data-pvkey="' + cssEsc(msg.id) + '"]');
    if (!el) return;
    if (msg.style != null) { if (msg.style) el.setAttribute('style', msg.style); else el.removeAttribute('style'); }
    el.innerHTML = '';
    const runs = Array.isArray(msg.runs) ? msg.runs : G.Runs.runsOf({ text: msg.text || '' });
    G.Runs.runsToDom(el, runs, false);
  }
  function cssEsc(s) { return String(s).replace(/["\\]/g, '\\$&'); }

  // 为每个文字叶子打上 data-pvkey，支持增量补丁
  function keyLeaves(node, nodes) {
    if (!node) return;
    if (node.textContent, node.children && node.children.length === 0 && node.tagName !== 'IMG' && node.tagName !== 'BR' && node.tagName !== 'HR') {
      const k = node.getAttribute && node.getAttribute('data-pvkey');
      if (!k) {
        // 文字叶子按模型顺序对应
        const next = nodes.next();
        if (next) node.setAttribute('data-pvkey', next);
      }
    }
    if (node.childNodes) Array.from(node.childNodes).forEach(c => keyLeaves(c, nodes));
  }
  function* walkLeaves(doc) {
    const out = [];
    (function rec(n) {
      if (!n) return;
      if (typeof n.text === 'string' || Array.isArray(n.runs)) { if (n.id) out.push(n.id); return; }
      (n.kids || []).forEach(rec);
    })({ kids: (doc.chapters || []).filter(c => c.tag !== 'cover' ? true : true) });
    // 按渲染顺序：cover 先
    for (const id of out) yield id;
  }
  function assignKeys() {
    if (!cur) return;
    const ids = Array.from(walkLeaves(cur.doc));
    let i = 0;
    const used = new Set();
    Array.from(main.children).forEach(root => {
      (function rec(el) {
        if (el.nodeType !== 1) return;
        const tag = el.tagName;
        const hasElemChild = Array.from(el.children).some(c => ['P', 'H1', 'H2', 'H3', 'H4', 'H5', 'H6', 'DIV', 'SECTION', 'LI', 'TD', 'TH', 'SPAN', 'A', 'STRONG', 'B', 'EM', 'I', 'U', 'S'].indexOf(c.tagName) >= 0);
        if (!hasElemChild && tag !== 'IMG' && tag !== 'HR' && tag !== 'TABLE' && tag !== 'COLGROUP' && el.getAttribute('data-pvkey') == null) {
          while (i < ids.length && used.has(ids[i])) i++;
          if (i < ids.length) { el.setAttribute('data-pvkey', ids[i]); used.add(ids[i]); i++; }
        }
        Array.from(el.children).forEach(rec);
      })(root);
    });
  }
  const _renderDoc = renderDoc;
  renderDoc = function (msg) { _renderDoc(msg); assignKeys(); };

  window.addEventListener('message', e => {
    const d = e.data;
    if (!d || typeof d !== 'object') return;
    try {
      if (d.type === 'doc') renderDoc(d);
      else if (d.type === 'patch') patchLeaf(d);
      else if (d.type === 'width') { paper.style.setProperty('--pw', d.width + 'px'); }
      else if (d.type === 'scrollTo') {
        if (d.from === 'main') {
          lastRatio = d.ratio || 0;
          const max = Math.max(0, scroller.scrollHeight - scroller.clientHeight);
          internalScroll = true;
          scroller.scrollTop = max * lastRatio;
          setTimeout(() => { internalScroll = false; }, 50);
        }
      }
    } catch (err) { console.error('preview error', err); }
  });

  let raf = 0;
  scroller.addEventListener('scroll', () => {
    if (internalScroll) return;
    if (raf) return;
    raf = requestAnimationFrame(() => {
      raf = 0;
      const max = Math.max(1, scroller.scrollHeight - scroller.clientHeight);
      lastRatio = scroller.scrollTop / max;
      if (window.parent && window.parent !== window) window.parent.postMessage({ type: 'userScroll', ratio: lastRatio }, '*');
    });
  }, { passive: true });

  // 图片解码后高度变化：按比例重定位一次
  main.addEventListener('load', () => {
    if (internalScroll) return;
    const max = Math.max(0, scroller.scrollHeight - scroller.clientHeight);
    if (lastRatio > 0) { internalScroll = true; scroller.scrollTop = max * lastRatio; setTimeout(() => { internalScroll = false; }, 50); }
  }, true);

  if (window.parent && window.parent !== window) window.parent.postMessage({ type: 'pv-ready' }, '*');
})();
