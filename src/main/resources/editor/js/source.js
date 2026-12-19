'use strict';
/* HTML 源代码模式：三视图（源码 / 分栏 / 预览）、语法高亮、行号、格式化、基础错误提示、实时预览、应用回编辑区。
 * 安全：源码用 DOMParser 解析（不执行脚本），重新构建模型时按白名单过滤；解析失败或内容异常时拒绝应用，避免丢失内容。 */
(function (G) {
  const U = G.util, R = G.Runs, esc = G.esc;
  const VOID = { img: 1, br: 1, hr: 1, col: 1, input: 1, meta: 1, link: 1 };
  const DROP = { script: 1, style: 1, iframe: 1, object: 1, embed: 1, form: 1, input: 1, button: 1, select: 1, textarea: 1, link: 1, meta: 1, base: 1, svg: 1, canvas: 1, video: 1, audio: 1, source: 1, template: 1, noscript: 1, dialog: 1 };
  const BLOCK = { section: 1, div: 1, article: 1, p: 1, h1: 1, h2: 1, h3: 1, h4: 1, h5: 1, h6: 1, ul: 1, ol: 1, li: 1, blockquote: 1, figure: 1, figcaption: 1, table: 1, thead: 1, tbody: 1, tfoot: 1, tr: 1, td: 1, th: 1, pre: 1, hr: 1, colgroup: 1, col: 1 };
  const st = { open: false, view: 'split', dirty: false, orig: '', owner: null, revision: 0, docId: null, prompt: false };

  function doc() { return G.App.active(); }
  function $id(id) { return document.getElementById(id); }

  // ============================================================
  // 模型 → 源代码
  // ============================================================
  function attrEsc(s) { return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
  function tagOpen(n, extra) {
    let s = '<' + (G.isImage(n) ? 'img' : G.Render.safeTag(n.tag)) + ' data-gen-id="' + attrEsc(n.id) + '"';
    if (n.attrs) {
      if (n.attrs['class']) s += ' class="' + attrEsc(n.attrs['class']) + '"';
      if (n.attrs.colspan) s += ' colspan="' + attrEsc(n.attrs.colspan) + '"';
      if (n.attrs.rowspan) s += ' rowspan="' + attrEsc(n.attrs.rowspan) + '"';
      if (n.attrs.title) s += ' title="' + attrEsc(n.attrs.title) + '"';
    }
    if (n.style) s += ' style="' + attrEsc(n.style) + '"';
    return s + (extra || '');
  }
  function nodeSource(doc, n) {
    if (n.tag === 'cover') return (n.kids || []).map(k => nodeSource(doc, k)).join('');
    if (G.isImage(n)) {
      if (n.pic && G.Model.assetMeta(doc, n.pic)) {
        return tagOpen(n, ' src="genesis://asset/' + encodeURIComponent(doc.docId) + '/' + encodeURIComponent(n.pic) + '" data-gen-pic="' + attrEsc(n.pic) + '" alt="' + attrEsc(n.alt || '') + '">');
      }
      return tagOpen(n, ' src="" alt="' + attrEsc(n.alt || '') + '" data-gen-missing="' + (n.remoteSrc ? 'remote' : '1') + '"' + (n.remoteSrc ? ' data-gen-remote="' + attrEsc(n.remoteSrc) + '"' : '') + (n.missingName ? ' data-gen-name="' + attrEsc(n.missingName) + '"' : '') + '>');
    }
    const tag = G.Render.safeTag(n.tag);
    if (tag === 'hr') return '<hr' + tagOpen(n) + '>';
    if (tag === 'col') return '<col' + tagOpen(n) + '>';
    let inner = '';
    if (G.isText(n)) {
      inner = Array.isArray(n.runs) ? R.runsToHtml(n.runs) : R.runsToPlainHtml(n.text || '');
    } else if (tag !== 'col' && tag !== 'hr') {
      inner = (n.kids || []).map(k => nodeSource(doc, k)).join('');
    }
    return tagOpen(n) + '>' + inner + '</' + tag + '>';
  }
  function toSource(doc) {
    const out = [];
    out.push('<!-- 起源图文 · 文章正文源代码（修改后点击「应用并返回」生效；标签不完整也不会丢失内容） -->');
    (doc.chapters || []).forEach(ch => {
      if (ch.tag === 'cover') {
        out.push('<section data-gen-cover="1" data-gen-chapter="' + attrEsc(ch.name || '题图') + '">');
        (ch.kids || []).forEach(k => out.push(nodeSource(doc, k)));
        out.push('</section>');
      } else {
        out.push('<section data-gen-chapter="' + attrEsc(ch.name || '') + '"' + (ch.style ? ' style="' + attrEsc(ch.style) + '"' : '') + '>');
        (ch.kids || []).forEach(k => out.push(nodeSource(doc, k)));
        out.push('</section>');
      }
    });
    return out.join('\n');
  }

  // ============================================================
  // 格式化（DOM 树 → 缩进文本）
  // ============================================================
  function isInlineContent(el) {
    if (!el.children || !el.children.length) return true;
    for (let i = 0; i < el.children.length; i++) {
      const t = el.children[i].tagName.toLowerCase();
      if (BLOCK[t] && t !== 'hr') return false;
    }
    return true;
  }
  function serializeFormatted(node, indent, out) {
    const pad = '  '.repeat(indent);
    if (node.nodeType === 3) {
      const t = node.nodeValue.replace(/\s+/g, ' ').trim();
      if (t) out.push(pad + esc(t));
      return;
    }
    if (node.nodeType === 8) { out.push(pad + '<!--' + node.nodeValue + '-->'); return; }
    if (node.nodeType !== 1) return;
    const tag = node.tagName.toLowerCase();
    let attrs = '';
    for (let i = 0; i < node.attributes.length; i++) {
      const a = node.attributes[i];
      if (/^on/i.test(a.name) || /^\s*javascript:/i.test(a.value)) continue;
      attrs += ' ' + a.name + '="' + attrEsc(a.value) + '"';
    }
    if (VOID[tag]) { out.push(pad + '<' + tag + attrs + '>'); return; }
    if (isInlineContent(node)) {
      // 内联内容保持单行
      let inner = '';
      for (let c = node.firstChild; c; c = c.nextSibling) {
        if (c.nodeType === 3) inner += esc(c.nodeValue.replace(/\s+/g, ' '));
        else if (c.nodeType === 1) { const ct = c.tagName.toLowerCase(); let ca = ''; for (let i = 0; i < c.attributes.length; i++) { const a = c.attributes[i]; if (/^on/i.test(a.name)) continue; ca += ' ' + a.name + '="' + attrEsc(a.value) + '"'; } if (VOID[ct]) inner += '<' + ct + ca + '>'; else inner += '<' + ct + ca + '>' + esc(c.textContent) + '</' + ct + '>'; }
      }
      inner = inner.trim();
      out.push(pad + '<' + tag + attrs + '>' + inner + '</' + tag + '>');
      return;
    }
    out.push(pad + '<' + tag + attrs + '>');
    for (let c = node.firstChild; c; c = c.nextSibling) serializeFormatted(c, indent + 1, out);
    out.push(pad + '</' + tag + '>');
  }
  function formatHtml(src) {
    try {
      const d = new DOMParser().parseFromString('<!DOCTYPE html><html><body>' + src + '</body></html>', 'text/html');
      const out = [];
      for (let c = d.body.firstChild; c; c = c.nextSibling) serializeFormatted(c, 0, out);
      return out.join('\n') || src.trim();
    } catch (e) { return src; }
  }

  // ============================================================
  // 语法高亮
  // ============================================================
  function highlight(src) {
    let out = '', i = 0;
    const len = src.length;
    const textEsc = s => esc(s).replace(/\n/g, '<span class="hl-br">\n</span>');
    while (i < len) {
      if (src.startsWith('<!--', i)) {
        const end = src.indexOf('-->', i + 4);
        const j = end < 0 ? len : end + 3;
        out += '<span class="hl-comment">' + esc(src.slice(i, j)) + '</span>';
        i = j;
      } else if (src[i] === '<' && /[a-zA-Z\/!]/.test(src[i + 1] || '')) {
        const end = src.indexOf('>', i + 1);
        const j = end < 0 ? len : end + 1;
        let tag = src.slice(i, j);
        // 标签内部着色：标签名、属性名、属性值
        let inner = '';
        let k = 0;
        const m = /^(<\/?)([a-zA-Z0-9-]+)/.exec(tag);
        if (m) { inner += '<span class="hl-punct">' + esc(m[1]) + '</span><span class="hl-tag">' + esc(m[2]) + '</span>'; k = m[0].length; }
        const rest = tag.slice(k);
        // 简化：逐个属性正则
        let r = rest;
        while (r.length) {
          const am = /^(\s+)([a-zA-Z_:][-a-zA-Z0-9_:.]*)(\s*=\s*)("[^"]*"|'[^']*'|[^\s>]+)?/.exec(r);
          if (am) {
            inner += esc(am[1]) + '<span class="hl-attr">' + esc(am[2]) + '</span>' + (am[3] ? '<span class="hl-punct">' + esc(am[3]) + '</span>' : '') + (am[4] ? '<span class="hl-val">' + esc(am[4]) + '</span>' : '');
            r = r.slice(am[0].length);
          } else {
            inner += '<span class="hl-punct">' + esc(r) + '</span>'; r = '';
          }
        }
        out += inner; i = j;
      } else {
        // 文本直到下一个 <
        let j = src.indexOf('<', i + 1);
        if (j < 0) j = len;
        out += textEsc(src.slice(i, j));
        i = j;
      }
    }
    return out + '\n';
  }

  // ============================================================
  // 基础错误检查
  // ============================================================
  function checkErrors(src) {
    const errs = [];
    // 逐行扫描标签配对
    const lines = src.split('\n');
    const stack = [];
    lines.forEach((line, li) => {
      const re = /<!--.*?-->|<\/?([a-zA-Z][a-zA-Z0-9-]*)((?:"[^"]*"|'[^']*'|[^'">])*)>/g;
      let m;
      while ((m = re.exec(line))) {
        const raw = m[0];
        if (raw.startsWith('<!--')) continue;
        const tag = m[1].toLowerCase();
        if (tag === 'script' || /^on[a-z]+\s*=/i.test(m[2] || '')) errs.push({ line: li + 1, msg: '检测到脚本或事件属性（' + tag + '），应用时会被移除', level: 'warn' });
        if (raw.startsWith('</')) {
          if (!stack.length) errs.push({ line: li + 1, msg: '多余的闭合标签 </' + tag + '>' });
          else {
            const top = stack[stack.length - 1];
            if (top.tag === tag) stack.pop();
            else {
              const idx = stack.map(x => x.tag).lastIndexOf(tag);
              if (idx >= 0) {
                while (stack.length - 1 > idx) { const un = stack.pop(); errs.push({ line: li + 1, msg: '第 ' + un.line + ' 行的 <' + un.tag + '> 没有闭合（遇到 </' + tag + '> 时自动闭合）' }); }
                stack.pop();
              } else errs.push({ line: li + 1, msg: '闭合标签 </' + tag + '> 没有对应的开始标签' });
            }
          }
        } else if (!VOID[tag] && !/\/\s*>$/.test(raw)) {
          stack.push({ tag, line: li + 1 });
        }
      }
    });
    stack.forEach(un => { if (un.tag !== 'html' && un.tag !== 'body') errs.push({ line: un.line, msg: '<' + un.tag + '> 尚未闭合（不完整的标签在应用时会自动补全，不会丢失内容）' }); });
    if (/<script[\s>]/i.test(src)) { /* 已逐行上报 */ }
    return errs.slice(0, 20);
  }

  // ============================================================
  // 源代码 → 模型
  // ============================================================
  function cleanStyle(s) {
    if (!s) return '';
    return String(s).replace(/expression\s*\([^)]*\)/gi, '').replace(/javascript\s*:/gi, '').replace(/url\s*\(\s*['"]?\s*javascript:[^)]*\)/gi, '').trim();
  }
  function cleanHref(h) {
    if (!h) return '';
    h = String(h).trim();
    return /^(https?:|mailto:|tel:|sms:)/i.test(h) ? h : '';
  }
  function safeAttrs(el) {
    const out = {};
    const cls = el.getAttribute('class'); if (cls) out['class'] = cls.replace(/[<>"'`]/g, '').slice(0, 200);
    const cs = el.getAttribute('colspan'); if (cs && /^\d+$/.test(cs) && +cs > 1) out.colspan = Math.min(50, +cs);
    const rs = el.getAttribute('rowspan'); if (rs && /^\d+$/.test(rs) && +rs > 1) out.rowspan = Math.min(50, +rs);
    const ti = el.getAttribute('title'); if (ti) out.title = ti.slice(0, 200);
    return Object.keys(out).length ? out : undefined;
  }
  function parseToChapters(doc, src) {
    const parsed = new DOMParser().parseFromString('<!DOCTYPE html><html><body>' + src + '</body></html>', 'text/html');
    const body = parsed.body;
    const oldIds = new Set(doc.nodes.keys());
    const used = new Set();
    const ctx = { dropped: 0, newAssets: [], stats: { text: 0, img: 0, added: 0 } };
    const idFor = (el) => {
      const gid = el.getAttribute('data-gen-id');
      if (gid && (oldIds.has(gid) || true) && !used.has(gid)) { used.add(gid); return gid; }
      const id = G.Model.newNodeId(doc, 'n');
      used.add(id);
      return id;
    };
    function convertChildren(el, parentTag) {
      const kids = [];
      for (let c = el.firstChild; c; c = c.nextSibling) {
        if (c.nodeType === 3) {
          const t = c.nodeValue;
          if (t && t.trim()) {
            // 松散文本 → 段落（继承父样式）
            const style = parentTag === 'section' || parentTag === 'div' ? (doc.bodyStyle || 'margin:0 0 18px;font-size:16px;line-height:1.8;color:#1d1d1f;') : '';
            kids.push(makeTextNode('p', style, t.replace(/\s+/g, ' '), undefined, idFor(c)));
          }
          continue;
        }
        if (c.nodeType !== 1) continue;
        const n = convertNode(c);
        if (Array.isArray(n)) n.forEach(x => { if (x) kids.push(x); }); else if (n) kids.push(n);
      }
      return kids;
    }
    function makeTextNode(tag, style, text, attrs, id, runs) {
      const n = { id: id || G.Model.newNodeId(doc, 'n'), tag, style: style || '' };
      n.orig = n.style;
      if (attrs) n.attrs = attrs;
      if (runs && runs.length > 1) n.runs = runs; else if (runs && runs.length === 1) {
        if (runs[0].style || runs[0].href) n.runs = runs; else n.text = runs[0].text;
      } else n.text = text || '';
      ctx.stats.text++;
      return n;
    }
    function convertNode(el) {
      const tag = el.tagName.toLowerCase();
      if (DROP[tag]) { ctx.dropped++; return null; }
      if (tag === 'img') return convertImage(el);
      const safe = G.Render.safeTag(tag);
      const rawStyle = cleanStyle(el.getAttribute('style') || '');
      const attrs = safeAttrs(el);
      // 判断是否只有内联内容
      let hasBlockChild = false, hasAnyElement = false;
      for (let c = el.firstChild; c; c = c.nextSibling) {
        if (c.nodeType === 1) { const t = c.tagName.toLowerCase(); if (DROP[t]) { hasAnyElement = true; continue; } if (BLOCK[t] && t !== 'hr') hasBlockChild = true; hasAnyElement = true; }
      }
      if (safe === 'hr') return { id: idFor(el), tag: 'hr', style: rawStyle, orig: rawStyle, attrs };
      if (safe === 'col') return { id: idFor(el), tag: 'col', style: rawStyle, orig: rawStyle, attrs };
      const isTextTag = safe === 'td' || safe === 'th' || safe === 'li' || safe === 'p' || safe === 'figcaption' || /^h[1-6]$/.test(safe) || safe === 'div' || safe === 'section' || safe === 'blockquote' || safe === 'pre' || safe === 'article' || safe === 'figure';
      if (!hasBlockChild && isTextTag && el.querySelector && el.querySelector('img')) {
        // 内联内容中夹带图片：把文本片段与图片拆成并列节点，避免图片被吞掉
        const out = [];
        let buf = null, bufTag = safe;
        const flush = () => {
          if (!buf) return;
          const tmp = document.createElement(safe);
          Array.from(buf).forEach(x => tmp.appendChild(x.cloneNode(true)));
          if (rawStyle) tmp.setAttribute('style', rawStyle);
          if (attrs) Object.keys(attrs).forEach(k => tmp.setAttribute(k, attrs[k]));
          tmp.removeAttribute('data-gen-id');
          const res = convertNode(tmp);
          if (Array.isArray(res)) res.forEach(x => out.push(x)); else if (res) out.push(res);
          buf = null;
        };
        for (let c = el.firstChild; c; c = c.nextSibling) {
          if (c.nodeType === 1 && c.tagName.toLowerCase() === 'img') { flush(); const im = convertNode(c); if (im) out.push(im); }
          else { if (!buf) buf = []; buf.push(c); }
          // 文本与内联元素逐个暂存；遇到块级子元素时交给容器路径（不会走到这里）
        }
        flush();
        return out;
      }
      if (!hasBlockChild && !(safe === 'table' || safe === 'thead' || safe === 'tbody' || safe === 'tfoot' || safe === 'tr' || safe === 'ul' || safe === 'ol' || safe === 'colgroup')) {
        if (isTextTag) {
          // 含内联内容的文本叶子
          const clone = el.cloneNode(true);
          // 清理脚本类子元素后再序列化
          Array.from(clone.querySelectorAll('script,style,iframe,object,embed')).forEach(x => x.remove());
          let runs = R.serializeDom(clone);
          runs = runs.map(r => {
            if (r.href) { const h = cleanHref(r.href); if (h) r.href = h; else delete r.href; }
            if (r.style) { r.style = cleanStyle(r.style); if (!r.style) delete r.style; }
            return r;
          }).filter(r => r.text);
          const text = R.plain(runs);
          return makeTextNode(safe, rawStyle, text, attrs, idFor(el), runs);
        }
      }
      // 容器
      const kids = convertChildren(el, safe);
      // 丢弃脚本等之后的容器
      const node = { id: idFor(el), tag: safe, style: rawStyle, orig: rawStyle };
      if (attrs) node.attrs = attrs;
      node.kids = kids;
      return node;
    }
    function convertImage(el) {
      const rawStyle = cleanStyle(el.getAttribute('style') || '');
      const alt = el.getAttribute('alt') || '';
      const attrs = safeAttrs(el);
      const n = { id: idFor(el), tag: 'img', alt: alt, style: rawStyle };
      const picAttr = el.getAttribute('data-gen-pic');
      const src = (el.getAttribute('src') || '').trim();
      const missingAttr = el.getAttribute('data-gen-missing');
      if (picAttr && G.Model.assetMeta(doc, picAttr) && !missingAttr) { n.pic = picAttr; }
      else if (/^genesis:\/\/asset\//i.test(src)) {
        const m = /^genesis:\/\/asset\/([^\/]+)\/(.+)$/i.exec(src);
        const pid = m ? decodeURIComponent(m[2]) : '';
        if (pid && G.Model.assetMeta(doc, pid)) n.pic = pid; else { n.missing = true; n.missingName = alt || pid || '图片'; }
      } else if (/^data:image\//i.test(src)) {
        let key = picAttr && el.hasAttribute('data-gen-pic') ? picAttr : null;
        const meta = G.Bridge.addAssetFromDataUrl(doc.id, src, alt || '图片');
        if (meta && meta.id) { n.pic = meta.id; ctx.newAssets.push(meta); }
        else { n.missing = true; n.missingName = alt || '内嵌图片（格式不支持）'; }
      } else if (/^(https?:)?\/\//i.test(src)) {
        n.remoteSrc = src; n.missing = true;
      } else {
        n.missing = true;
        n.missingName = el.getAttribute('data-gen-name') || src || alt || '未指定图片';
      }
      if (missingAttr && n.pic && !G.Model.assetMeta(doc, n.pic)) { delete n.pic; n.missing = true; }
      if (n.pic) ctx.stats.img++;
      if (attrs) n.attrs = attrs;
      return n;
    }

    const chapters = [];
    let loose = null; // 未被 data-gen-chapter 包裹的顶层内容归入此章节
    const looseCollect = [];
    function flushLoose() {
      if (!looseCollect.length) { loose = null; return; }
      let name = '';
      for (const n of looseCollect) {
        let f = null;
        if (G.isText(n) && /^h[1-6]$/.test(n.tag || '')) { f = n; break; }
        if (!f) { G.Model.walk(n, x => { if (!f && G.isText(x) && /^h[1-6]$/.test(x.tag || '')) f = x; }); }
        if (f) { name = R.plain(R.runsOf(f)).trim(); break; }
      }
      chapters.push({ id: G.Model.newNodeId(doc, 'ch'), tag: 'section', name: name || '正文', style: '', kids: looseCollect.splice(0, looseCollect.length) });
      loose = null;
    }
    for (let c = body.firstChild; c; c = c.nextSibling) {
      if (c.nodeType === 3) { if (c.nodeValue && c.nodeValue.trim()) { looseCollect.push(makeTextNode('p', doc.bodyStyle || 'margin:0 0 18px;font-size:16px;line-height:1.8;color:#1d1d1f;', c.nodeValue.trim(), undefined)); } continue; }
      if (c.nodeType === 8) continue;
      if (c.nodeType !== 1) continue;
      const tag = c.tagName.toLowerCase();
      if (DROP[tag]) { ctx.dropped++; continue; }
      if (c.hasAttribute('data-gen-chapter') || c.hasAttribute('data-gen-cover')) {
        flushLoose();
        const isCover = c.hasAttribute('data-gen-cover');
        const name = c.getAttribute('data-gen-chapter') || (isCover ? '题图' : '新章节');
        if (isCover) {
          // 题图：内部每个直接子元素变为独立子节点
          const kids = convertChildren(c, 'cover');
          chapters.push({ id: G.Model.newNodeId(doc, 'ch'), tag: 'cover', name: name || '题图', kids });
        } else {
          const rawStyle = cleanStyle(c.getAttribute('style') || '');
          const kids = convertChildren(c, 'section');
          chapters.push({ id: G.Model.newNodeId(doc, 'ch'), tag: G.Render.safeTag(tag), name, style: rawStyle, orig: rawStyle, kids });
        }
      } else {
        // 顶层松散元素：归入「正文」章节（或作为带标题的新章节）
        const n = convertNode(c);
        if (n) looseCollect.push(n);
      }
    }
    flushLoose();
    // 题图章节的 kids 如果为空则移除
    return { chapters, ctx };
  }

  // ============================================================
  // 界面
  // ============================================================
  function layout() {
    const d = doc();
    const view = st.view;
    const host = $id('sourceView');
    host.innerHTML =
      '<div class="src-head">' +
      '<div class="src-title">' + G.icon('code', 16) + ' <b>HTML 源代码</b><span class="tip">修改正文的 HTML 结构与内联样式；点击「应用并返回」生效</span></div>' +
      '<div class="src-views">' +
      '<button data-sv="edit"' + (view === 'edit' ? ' class="active"' : '') + '>' + G.icon('code', 14) + ' 源码</button>' +
      '<button data-sv="split"' + (view === 'split' ? ' class="active"' : '') + '>' + G.icon('columns', 14) + ' 分栏</button>' +
      '<button data-sv="preview"' + (view === 'preview' ? ' class="active"' : '') + '>' + G.icon('eye', 14) + ' 预览</button>' +
      '</div>' +
      '<div class="src-acts">' +
      '<button class="btn outline sm" id="srcFormat" title="按层级缩进重新排版">' + G.icon('list', 14) + ' 格式化</button>' +
      '<button class="btn outline sm" id="srcCopy" title="复制全部源代码">' + G.icon('copy', 14) + ' 复制</button>' +
      '<button class="btn outline sm" id="srcCancel">取消</button>' +
      '<button class="btn primary sm" id="srcApply">' + G.icon('check', 14) + ' 应用并返回</button>' +
      '</div></div>' +
      '<div class="src-body view-' + view + '">' +
      '<div class="src-editor-wrap">' +
      '<div class="src-gutter" id="srcGutter"></div>' +
      '<div class="src-code">' +
      '<pre class="src-hl" id="srcHl" aria-hidden="true"></pre>' +
      '<textarea id="srcArea" spellcheck="false" wrap="off" autocomplete="off" autocapitalize="off" autocorrect="off"></textarea>' +
      '</div></div>' +
      '<div class="src-preview"><div class="src-prev-label">' + G.icon('eye', 13) + ' 实时预览 <span class="tip">（与手机预览同宽渲染）</span></div><div class="src-prev-scroll"><div class="src-prev-paper" id="srcPrev"></div></div></div>' +
      '</div>' +
      '<div class="src-foot"><span id="srcStat"></span><span id="srcErrs"></span></div>';
  }
  function refreshGutter(area) {
    const n = area.value.split('\n').length;
    let g = '';
    for (let i = 1; i <= n; i++) g += i + '\n';
    const gut = $id('srcGutter');
    gut.textContent = g;
    gut.scrollTop = area.scrollTop;
  }
  function syncHighlight() {
    const area = $id('srcArea'), hl = $id('srcHl');
    if (!area) return;
    hl.innerHTML = highlight(area.value);
    hl.scrollTop = area.scrollTop; hl.scrollLeft = area.scrollLeft;
  }
  let prevTimer = null;
  function schedulePreview() {
    if (prevTimer) clearTimeout(prevTimer);
    prevTimer = setTimeout(runPreview, 280);
  }
  function runPreview() {
    const area = $id('srcArea'); if (!area) return;
    const d = doc(); if (!d) return;
    const src = area.value;
    const errs = checkErrors(src);
    const errEl = $id('srcErrs');
    errEl.innerHTML = errs.length ? '<span class="src-err">' + G.icon('warn', 13) + ' ' + errs.length + ' 处提示：' + esc(errs[0].msg) + (errs.length > 1 ? ' 等' : '') + '</span>' : '<span class="src-ok">' + G.icon('ok2', 13) + ' 标签结构完整</span>';
    errEl.title = errs.map(e => '第 ' + e.line + ' 行：' + e.msg).join('\n');
    const prev = $id('srcPrev'); if (!prev) return;
    // 渲染预览：按白名单做字符串级清理后交给浏览器解析（仅用于显示，不执行任何脚本）
    try {
      let h = String(src);
      h = h.replace(/<!--[\s\S]*?-->/g, '');
      h = h.replace(/<(script|style|iframe|object|embed|form|select|textarea|link|meta|base|svg|canvas|video|audio|noscript|template)\b[^>]*>[\s\S]*?<\/\1\s*>/gi, '');
      h = h.replace(/<(script|style|iframe|object|embed|input|button|link|meta|base|svg|canvas|video|audio|source)\b[^>]*\/?>/gi, '');
      h = h.replace(/\son[a-z]+\s*=\s*("[^"]*"|'[^']*'|[^\s>]+)/gi, '');
      h = h.replace(/\sdata-gen-[a-z-]+\s*=\s*("[^"]*"|'[^']*'|[^\s>]+)/gi, '');
      h = h.replace(/(href|src)\s*=\s*("|')\s*(?:javascript|vbscript):[^"']*\2/gi, '$1=$2#$2');
      const cssRaw = (d.exportCss || '').replace(/\bmain\b/g, '.src-prev-paper').replace(/\bbody\b/g, '.src-prev-paper');
      prev.innerHTML = '<style>' + cssRaw + '</style>';
      const main = document.createElement('main');
      main.className = 'gen-article';
      main.innerHTML = h;
      // 无法本地加载的图片（如外部地址）显示为占位样式
      main.querySelectorAll('img').forEach(im => {
        const s0 = im.getAttribute('src') || '';
        if (!/^(genesis:\/\/|data:image\/)/i.test(s0)) { im.classList.add('src-missing'); im.removeAttribute('src'); }
      });
      prev.appendChild(main);
    } catch (e) { prev.innerHTML = '<p class="tip" style="padding:16px">预览生成失败：' + esc(e.message) + '</p>'; }
  }
  function setView(v) {
    st.view = v;
    if (!st.open) return;
    const cur = $id('srcArea').value;
    layout();
    attach();
    $id('srcArea').value = cur;
    refreshGutter($id('srcArea')); syncHighlight(); runPreview(); updateStat();
  }
  function updateStat() {
    const area = $id('srcArea'); if (!area) return;
    const v = area.value;
    const el = $id('srcStat');
    el.textContent = v.length.toLocaleString('zh-CN') + ' 个字符 · ' + v.split('\n').length + ' 行' + (st.dirty ? ' · 已修改（未应用）' : '');
    el.classList.toggle('dirty', st.dirty);
  }
  function attach() {
    const area = $id('srcArea');
    if (!area) return;
    area.value = st.orig;
    area.addEventListener('input', () => { st.dirty = area.value !== st.orig; refreshGutter(area); syncHighlight(); updateStat(); schedulePreview(); });
    area.addEventListener('scroll', () => {
      $id('srcHl').scrollTop = area.scrollTop; $id('srcHl').scrollLeft = area.scrollLeft;
      $id('srcGutter').scrollTop = area.scrollTop;
    });
    area.addEventListener('keydown', e => {
      if (e.key === 'Tab' && !e.ctrlKey && !e.altKey) { e.preventDefault(); const s = area.selectionStart, en = area.selectionEnd; area.setRangeText('  ', s, en, 'end'); area.dispatchEvent(new Event('input', { bubbles: true })); }
      // Ctrl+S 由 document 捕获阶段统一处理（应用源码并保存工程），这里不再单独响应，避免重复触发
    });
    const host = $id('sourceView');
    host.querySelectorAll('[data-sv]').forEach(b => b.addEventListener('click', () => setView(b.dataset.sv)));
    $id('srcFormat').addEventListener('click', () => {
      const f = formatHtml(area.value);
      area.value = f; st.dirty = f !== st.orig; refreshGutter(area); syncHighlight(); updateStat(); runPreview();
      U.toast('已格式化（缩进 2 空格）');
    });
    $id('srcCopy').addEventListener('click', () => { G.Bridge.copyText(area.value); U.toast('已复制源代码'); });
    $id('srcCancel').addEventListener('click', () => cancel());
    $id('srcApply').addEventListener('click', () => apply());
    refreshGutter(area); syncHighlight(); updateStat(); runPreview();
  }

  function open() {
    const d = doc();
    if (!d) { U.toast('请先打开一篇文章', true); return; }
    if (st.open) { $id('srcArea') && $id('srcArea').focus(); return; }
    if (G.App.fullPreview) G.App.toggleFullPreview();
    if (G.Find && G.Find.isOpen()) G.Find.close();
    if (d.imageJobs && d.imageJobs.size) { U.toast('请等图片处理完成后再编辑源代码'); return; }
    if (d.state.mode === 'read') G.App.setMode('edit');
    st.open = true; st.dirty = false; st.docId = d.id;
    st.owner = d; st.revision = d.rev || 0; st.prompt = false;
    st.orig = toSource(d);
    document.body.classList.add('source-on');
    const host = $id('sourceView');
    host.hidden = false;
    layout(); attach();
    if (G.App.refreshModeButtons) G.App.refreshModeButtons();
    setTimeout(() => { const a = $id('srcArea'); if (a) a.focus(); }, 40);
    U.closeMenus();
  }
  function close() {
    if (prevTimer) { clearTimeout(prevTimer); prevTimer = null; }
    st.open = false; st.dirty = false; st.docId = null; st.owner = null; st.revision = 0; st.prompt = false;
    const host = $id('sourceView');
    if (host) { host.hidden = true; host.innerHTML = ''; }
    document.body.classList.remove('source-on');
    if (G.App.refreshModeButtons) G.App.refreshModeButtons();
  }
  /** 不询问直接关闭（用于确认放弃后） */
  function forceClose() { close(); }
  function isOpen() { return !!st.open; }
  function isDirty() { return !!(st.open && st.dirty); }
  function docId() { return st.docId || null; }
  /**
   * 离开源代码模式前的统一守卫（切标签、新建/打开、关闭、保存、退出、打开其它对话框等）：
   * 无修改→直接关闭源码视图并继续；有未应用修改→弹窗让用户选择「继续编辑 / 放弃修改 / 应用修改」，
   * 选择放弃或应用成功后自动继续原来的操作（next 回调）；选择继续编辑（或关闭弹窗）则保持源码视图并调用 onCancel。
   */
  function promptApplyBeforeLeave(next, onCancel) {
    if (!st.open) return true;
    if (!st.dirty) { close(); return true; }
    if (st.prompt) return false;
    st.prompt = true;
    let handled = false;
    const finish = (fn) => {
      if (handled) return; handled = true; st.prompt = false;
      try { if (fn) fn(); } catch (e) { console.error(e); }
    };
    U.modal({
      title: '有未应用的源代码修改',
      html: '<p>是否将修改应用到《' + esc((st.owner && st.owner.title) || '未命名文章') + '》？放弃后这些源码修改将丢失。</p>',
      buttons: [
        { label: '继续编辑', cls: 'outline', onClick: () => finish(() => { if (onCancel) onCancel(); }) },
        { label: '放弃修改', cls: 'outline danger-txt', onClick: () => finish(() => { close(); if (next) next(); }) },
        { label: '应用修改', cls: 'primary', onClick: () => finish(() => { if (apply() && next) next(); }) }
      ],
      onClose: () => { if (!handled) finish(() => { if (onCancel) onCancel(); }); }
    });
    return false;
  }
  async function cancel() {
    if (st.dirty) {
      const ok = await U.confirm('放弃源代码修改', '<p>源代码中还有尚未应用的修改，取消后将丢失这些修改。</p>', '放弃修改', true);
      if (!ok) return;
    }
    close();
  }
  function apply() {
    // 始终应用回打开源码时所属的那篇文档；若已不是当前文章或文章在此期间被改动过则拒绝，避免写错文档或覆盖新修改
    const d = st.owner;
    const activeDoc = doc();
    const area = $id('srcArea');
    if (!d || !area) return false;
    if (activeDoc !== d || G.App.activeId !== d.id || (d.rev || 0) !== st.revision) {
      U.toast('原文章已变化或不再是当前文章，无法覆盖。请先复制并保留当前源代码。', true, 4500);
      return false;
    }
    const src = area.value.trim();
    if (!src) { U.toast('源代码为空，已取消应用（不会清空文章）', true, 3600); return false; }
    let built;
    try { built = parseToChapters(d, src); } catch (e) { U.toast('解析失败：' + e.message + '，已保留原内容', true, 4500); return false; }
    const { chapters, ctx } = built;
    // 内容丢失保护：原文章有文字/图片，而新源码解析不出任何文字与图片
    let newText = 0, newImg = 0;
    chapters.forEach(ch => G.Model.walk(ch, n => { if (G.isImage(n)) newImg++; else if (G.isText(n) && R.plain(R.runsOf(n)).trim()) newText++; }));
    const hadContent = (d.chapters || []).some(ch => { let f = false; G.Model.walk(ch, n => { if (G.isImage(n) || (G.isText(n) && R.plain(R.runsOf(n)).trim())) f = true; }); return f; });
    if (hadContent && newText === 0 && newImg === 0) {
      U.toast('源代码中没有可识别的正文内容，为避免丢失内容已取消应用', true, 4500);
      return false;
    }
    if (!chapters.some(ch => (ch.kids || []).length)) { U.toast('源代码中没有可显示的内容，已取消应用', true, 4000); return false; }
    G.Model.remember(d);
    d.chapters = chapters;
    d.selected = null; d.multi = []; d.collapsed = {};
    ctx.newAssets.forEach(m => { if (G.Images && G.Images.addAsset) G.Images.addAsset(d, m); });
    close();
    G.Render.renderAll(d);
    G.Model.changed(d, 'structure');
    U.toast('已应用源代码修改' + (ctx.dropped ? '（已移除 ' + ctx.dropped + ' 个不兼容元素）' : '') + '，可用 Ctrl+Z 撤销', false, 3600);
    return true;
  }

  G.Source = { open, close: cancel, cancel, forceClose, isOpen, isDirty, docId, apply, promptApplyBeforeLeave, toSource, formatHtml, highlight, checkErrors };
})(window.G = window.G || {});
