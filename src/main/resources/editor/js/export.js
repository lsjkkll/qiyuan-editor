'use strict';
/* 导出渲染页：供 Java 侧隐藏 WebView 渲染文章并做长图 / PDF 截图。 */
(function () {
  const G = window.G;
  const WHITELIST = { section: 1, div: 1, article: 1, p: 1, h1: 1, h2: 1, h3: 1, h4: 1, h5: 1, h6: 1, ul: 1, ol: 1, li: 1, blockquote: 1, figure: 1, figcaption: 1, table: 1, thead: 1, tbody: 1, tfoot: 1, tr: 1, td: 1, th: 1, pre: 1, hr: 1, colgroup: 1, col: 1 };
  const main = document.getElementById('expMain');
  const cssEl = document.getElementById('expCss');
  let pendingImgs = 0;

  function safeTag(t) { t = String(t || '').toLowerCase(); return t === 'cover' ? 'section' : (WHITELIST[t] ? t : 'div'); }
  function build(doc, docId, n) {
    if (n.tag === 'cover') {
      const frag = document.createDocumentFragment();
      (n.kids || []).forEach(k => frag.appendChild(build(doc, docId, k)));
      return frag;
    }
    const isText = n && (typeof n.text === 'string' || Array.isArray(n.runs));
    const isImg = n && (typeof n.pic === 'string' || typeof n.remoteSrc === 'string' || n.missing === true);
    if (isImg) {
      const missing = !!n.remoteSrc || n.missing === true || (n.pic && !(doc.assets && doc.assets[n.pic]));
      if (missing) {
        const ph = document.createElement('span');
        ph.className = 'imgMissing';
        ph.setAttribute('style', n.style || 'display:block;');
        ph.innerHTML = '<b>' + (n.remoteSrc ? '网络图片待下载' : '图片缺失') + '</b><small>' + String(n.alt || n.missingName || '').replace(/</g, '&lt;') + '</small>';
        return ph;
      }
      const img = document.createElement('img');
      if (n.style) img.setAttribute('style', n.style);
      if (n.attrs) { if (n.attrs['class']) img.setAttribute('class', n.attrs['class']); if (n.attrs.title) img.setAttribute('title', n.attrs.title); }
      img.src = 'genesis://asset/' + encodeURIComponent(docId) + '/' + encodeURIComponent(n.pic);
      img.alt = n.alt || '';
      pendingImgs++;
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
    if (isText) { G.Runs.runsToDom(e, G.Runs.runsOf(n), false); return e; }
    if (tag === 'hr' || tag === 'col') return e;
    (n.kids || []).forEach(k => e.appendChild(build(doc, docId, k)));
    return e;
  }

  window.__expRender = function (payloadJson) {
    let p;
    try { p = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson; } catch (e) { return 'ERR'; }
    window.__expReady = false;
    pendingImgs = 0;
    cssEl.textContent = p.css || '';
    const doc = Object.assign({}, p.doc || {});
    doc.assets = p.assets || {};
    const frag = document.createDocumentFragment();
    (doc.chapters || []).forEach(ch => {
      if (ch.tag === 'cover') (ch.kids || []).forEach(k => frag.appendChild(build(doc, p.docId, k)));
      else if ((ch.kids || []).length) frag.appendChild(build(doc, p.docId, ch));
    });
    main.innerHTML = '';
    main.appendChild(frag);
    const imgs = Array.from(main.querySelectorAll('img'));
    let left = imgs.length, failed = 0, done = false;
    window.__expMissing = 0; window.__expFailed = 0;
    // 只有全部图片加载结束（成功或失败）才标记 ready；超时未完成的，将剩余数量暴露给宿主以便中止导出而不是静默截缺图
    const finish = () => { if (!done) { done = true; window.__expReady = true; window.__expMissing = left; window.__expFailed = failed; } };
    if (!left) { setTimeout(finish, 60); return 'OK'; }
    const check = () => { if (--left <= 0) setTimeout(finish, 120); };
    imgs.forEach(im => {
      if (im.complete) {
        if (im.naturalWidth > 0) check(); else { failed++; check(); }
      } else {
        im.addEventListener('load', check, { once: true });
        im.addEventListener('error', () => { failed++; check(); }, { once: true });
      }
    });
    setTimeout(finish, 30000);
    return 'OK';
  };
  window.__expHeight = function () {
    const r = document.getElementById('expRoot').getBoundingClientRect();
    return Math.max(1, Math.ceil(r.height));
  };
})();
