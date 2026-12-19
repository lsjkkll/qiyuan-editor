'use strict';
/* 模型 → DOM / HTML 渲染。静态导出永远由模型重建，绝不从可编辑 DOM 取内容。 */
(function (G) {
  const esc = G.esc, U = G.util;
  const TAG_WHITELIST = { section: 1, div: 1, article: 1, p: 1, h1: 1, h2: 1, h3: 1, h4: 1, h5: 1, h6: 1, ul: 1, ol: 1, li: 1, blockquote: 1, figure: 1, figcaption: 1, table: 1, thead: 1, tbody: 1, tfoot: 1, tr: 1, td: 1, th: 1, pre: 1, hr: 1, colgroup: 1, col: 1 };

  function safeTag(tag) {
    const t = String(tag || '').toLowerCase();
    if (t === 'cover') return 'section';
    return TAG_WHITELIST[t] ? t : 'div';
  }
  function applyAttrs(el, n) {
    if (n.attrs) {
      if (n.attrs['class']) el.setAttribute('class', n.attrs['class']);
      if (n.attrs.colspan) el.setAttribute('colspan', String(n.attrs.colspan));
      if (n.attrs.rowspan) el.setAttribute('rowspan', String(n.attrs.rowspan));
      if (n.attrs.href && el.tagName === 'A') el.setAttribute('href', n.attrs.href);
      if (n.attrs.title) el.setAttribute('title', n.attrs.title);
    }
  }
  function attrsHtml(n) {
    let s = '';
    if (n.attrs) {
      if (n.attrs['class']) s += ' class="' + esc(n.attrs['class']) + '"';
      if (n.attrs.colspan) s += ' colspan="' + esc(n.attrs.colspan) + '"';
      if (n.attrs.rowspan) s += ' rowspan="' + esc(n.attrs.rowspan) + '"';
      if (n.attrs.title) s += ' title="' + esc(n.attrs.title) + '"';
    }
    return s;
  }

  function isMissingImg(doc, n) {
    if (n.remoteSrc) return true;
    if (n.missing === true) return true;
    if (n.pic && !G.Model.assetMeta(doc, n.pic)) return true;
    return false;
  }
  function missingReason(doc, n) {
    if (n.remoteSrc) return '网络图片待下载';
    return '图片缺失';
  }

  /** 编辑 / 预览 DOM 构建。mode: 'edit' | 'read' */
  function makeNode(doc, n, mode) {
    if (n.tag === 'cover') {
      const frag = document.createDocumentFragment();
      (n.kids || []).forEach(k => frag.appendChild(makeNode(doc, k, mode)));
      return frag;
    }
    if (G.isImage(n)) {
      if (isMissingImg(doc, n)) {
        const ph = document.createElement('span');
        ph.className = 'imgMissing';
        ph.setAttribute('style', (n.style || '') || 'display:block;');
        if (mode === 'edit') {
          ph.dataset.key = n.id;
          ph.setAttribute('contenteditable', 'false');
          ph.title = '点击进行重新关联或下载';
        }
        ph.innerHTML = '<i>' + G.icon('photo', 20) + '</i><b>' + missingReason(doc, n) + '</b><small>' + esc(n.missingName || n.alt || n.remoteSrc || '') + '</small>';
        return ph;
      }
      const img = document.createElement('img');
      if (n.style) img.setAttribute('style', n.style);
      applyAttrs(img, n);
      img.src = G.Model.assetUrl(doc, n.pic);
      img.alt = n.alt || '';
      img.draggable = mode === 'edit';
      if (mode === 'edit') {
        img.dataset.key = n.id;
        img.title = '单击编辑图片，拖到另一张图片上可交换位置';
      }
      img.loading = 'eager';
      return img;
    }
    const tag = safeTag(n.tag);
    const e = document.createElement(tag);
    if (n.style) e.setAttribute('style', n.style);
    applyAttrs(e, n);
    if (G.isText(n)) {
      const runs = G.Runs.runsOf(n);
      if (mode === 'edit') {
        e.setAttribute('contenteditable', 'true');
        e.spellcheck = false;
        e.dataset.key = n.id;
        if (tag !== 'pre' && !/white-space/i.test(n.style || '')) e.style.whiteSpace = 'pre-wrap';
      }
      G.Runs.runsToDom(e, runs, false);
      return e;
    }
    if (tag === 'hr' || tag === 'col') return e;
    (n.kids || []).forEach(k => e.appendChild(makeNode(doc, k, mode)));
    return e;
  }

  function drawPaper(doc, mode) {
    const paper = G.$('paper');
    const m = mode || 'edit';
    const main = document.createElement('main');
    main.className = 'gen-article';
    (doc.chapters || []).forEach((ch, idx) => {
      if (doc.collapsed && doc.collapsed[ch.id]) return;
      if (ch.tag === 'cover') (ch.kids || []).forEach(k => { const ke = makeNode(doc, k, m); if (ke.nodeType === 1) ke.dataset.chap = String(idx); main.appendChild(ke); });
      else if ((ch.kids || []).length || m === 'edit') {
        const el = makeNode(doc, ch, m);
        if (el.nodeType === 1) el.dataset.chap = String(idx);
        main.appendChild(el);
      }
    });
    paper.innerHTML = '';
    paper.appendChild(main);
    const styleEl = G.$('articleCss');
    if (styleEl) styleEl.textContent = doc.editorCss || '';
  }

  function redrawLeaf(doc, n, mode) {
    const old = document.querySelector('#paper [data-key="' + cssEsc(n.id) + '"]');
    if (!old) return null;
    const neu = makeNode(doc, n, mode || 'edit');
    old.parentNode.replaceChild(neu, old);
    return neu;
  }
  function cssEsc(s) { return String(s).replace(/["\\]/g, '\\$&'); }

  // ---------------- 静态 HTML 生成 ----------------
  function nodeHtml(doc, n) {
    if (n.tag === 'cover') return (n.kids || []).map(k => nodeHtml(doc, k)).join('');
    if (G.isImage(n)) {
      if (isMissingImg(doc, n)) {
        return '<span class="imgMissing" style="' + esc(n.style || 'display:block;') + '"><b>' + missingReason(doc, n) + '</b><small>' + esc(n.missingName || n.alt || '') + '</small></span>';
      }
      return '<img src="' + esc(G.Model.assetUrl(doc, n.pic)) + '" alt="' + esc(n.alt || '') + '"' + (n.style ? ' style="' + esc(n.style) + '"' : '') + attrsHtml(n) + '>';
    }
    const tag = safeTag(n.tag);
    let inner = '';
    if (G.isText(n)) {
      inner = Array.isArray(n.runs) ? G.Runs.runsToHtml(n.runs) : G.Runs.runsToPlainHtml(n.text || '');
    } else if (tag === 'hr' || tag === 'col') {
      inner = '';
    } else {
      inner = (n.kids || []).map(k => nodeHtml(doc, k)).join('');
    }
    return '<' + tag + attrsHtml(n) + (n.style ? ' style="' + esc(n.style) + '"' : '') + '>' + inner + '</' + tag + '>';
  }

  /** 文章主体 HTML（图片为 genesis://asset/… 占位地址，由 Java 侧内联为 data URI）。 */
  function writeArticle(doc) {
    return (doc.chapters || []).map(ch => {
      if (ch.tag === 'cover') return (ch.kids || []).map(k => nodeHtml(doc, k)).join('');
      if (!(ch.kids || []).length) return '';
      return nodeHtml(doc, ch);
    }).join('');
  }

  function plainTextOfNode(n) {
    if (G.isImage(n)) return '';
    if (G.isText(n)) return Array.isArray(n.runs) ? G.Runs.plain(n.runs) : (n.text || '');
    const sep = n.tag === 'tr' ? '\t' : '\n';
    return (n.kids || []).map(plainTextOfNode).filter(Boolean).join(sep);
  }
  /** 纯文本：章节间空行分隔。 */
  function plainText(doc) {
    return (doc.chapters || []).map(plainTextOfNode).map(s => s.trim()).filter(Boolean).join('\n\n');
  }
  function wordCount(doc) {
    let count = 0;
    (doc.chapters || []).forEach(ch => G.Model.walk(ch, n => {
      if (G.isText(n)) {
        const t = Array.isArray(n.runs) ? G.Runs.plain(n.runs) : (n.text || '');
        const m = t.match(/[\u3400-\u9fff]|[a-zA-Z0-9]+(?:\.[0-9]+)?/g);
        if (m) count += m.length;
      }
    }));
    return count;
  }

  function renderAll(doc, opts) {
    G.Model.index(doc);
    drawPaper(doc, doc.state && doc.state.mode === 'read' ? 'read' : 'edit');
    if (G.Panels) { G.Panels.drawOutline(); G.Panels.drawGallery(); }
    if (G.Edit) G.Edit.markSelection();
    if (G.Inspector) G.Inspector.render();
    if (G.Chrome) G.Chrome.updateStats();
    G.App.historyButtons();
    G.scheduleScroll();
  }

  G.Render = { makeNode, drawPaper, redrawLeaf, writeArticle, nodeHtml, plainText, plainTextOfNode, wordCount, renderAll, isMissingImg, safeTag };
})(window.G = window.G || {});
