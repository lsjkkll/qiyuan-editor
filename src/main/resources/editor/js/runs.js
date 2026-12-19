'use strict';
/* 内联富文本 runs 模型：段落内局部样式的数据结构与算法。
 * run = { style?: "font-weight:700;color:#c00;", href?: "https://…", text: "…" }
 * run 的 style 只保存"规范化"的内联声明（粗体/斜体/下划线/删除线/颜色/背景/字号/字体/字间距/垂直对齐）。 */
(function (G) {
  const ORDER = ['font-weight', 'font-style', 'text-decoration', 'color', 'background-color', 'font-size', 'font-family', 'letter-spacing', 'vertical-align', 'line-height'];
  const esc = G.esc;

  function styleMap(styleStr) {
    const m = {};
    G.util.style.parse(styleStr || '').forEach(([k, v]) => { m[k] = v; });
    return m;
  }
  function mapToStyle(m) {
    const out = [];
    ORDER.forEach(k => { if (m[k] != null && m[k] !== '') out.push(k + ':' + m[k]); });
    Object.keys(m).forEach(k => { if (ORDER.indexOf(k) < 0 && m[k] != null && m[k] !== '' && k !== 'text-decoration' ) out.push(k + ':' + m[k]); });
    return out.length ? out.join(';') + ';' : '';
  }
  function addDeco(m, deco) {
    const cur = (m['text-decoration'] || '').trim();
    if (!cur || cur === 'none') m['text-decoration'] = deco;
    else if (cur.indexOf(deco) < 0) m['text-decoration'] = cur + ' ' + deco;
  }
  function delDeco(m, deco) {
    const cur = (m['text-decoration'] || '').trim();
    if (!cur) return;
    const rest = cur.split(/\s+/).filter(x => x && x !== deco && x !== 'none');
    if (rest.length) m['text-decoration'] = rest.join(' '); else delete m['text-decoration'];
  }
  function isBoldWeight(w) {
    if (!w) return false;
    const lw = String(w).trim().toLowerCase();
    if (lw === 'bold' || lw === 'bolder') return true;
    const n = parseFloat(lw);
    return !isNaN(n) && n >= 600;
  }
  function tagSemantics(m, tag) {
    switch (tag) {
      case 'strong': case 'b': m['font-weight'] = '700'; break;
      case 'em': case 'i': case 'cite': case 'var': case 'dfn': m['font-style'] = 'italic'; break;
      case 'u': case 'ins': addDeco(m, 'underline'); break;
      case 's': case 'strike': case 'del': addDeco(m, 'line-through'); break;
      case 'mark': m['background-color'] = '#ffef9e'; break;
      case 'sub': m['vertical-align'] = 'sub'; break;
      case 'sup': m['vertical-align'] = 'super'; break;
      case 'code': case 'tt': case 'kbd': case 'samp': m['font-family'] = "Consolas,'Courier New',monospace"; break;
      case 'small': m['font-size'] = '0.85em'; break;
      case 'big': m['font-size'] = '1.2em'; break;
      default: break;
    }
  }
  function applyDecls(m, styleAttr) {
    G.util.style.parse(styleAttr || '').forEach(([k, v]) => {
      v = String(v).replace(/!important/gi, '').trim();
      if (!v) return;
      if (k === 'text-decoration' || k === 'text-decoration-line') {
        if (v.indexOf('underline') >= 0) addDeco(m, 'underline');
        if (v.indexOf('line-through') >= 0) addDeco(m, 'line-through');
        if (v === 'none') delete m['text-decoration'];
      } else if (k === 'font-weight') {
        m['font-weight'] = isBoldWeight(v) ? '700' : (/^normal$/i.test(v) ? '' : v);
        if (!m['font-weight']) delete m['font-weight'];
      } else if (k === 'font-style') {
        if (/italic|oblique/i.test(v)) m['font-style'] = 'italic'; else delete m['font-style'];
      } else if (k === 'font') {
        // font 简写：只处理明显的粗体/斜体标记
        const low = v.toLowerCase();
        if (/\b(bold|[6-9]00)\b/.test(low)) m['font-weight'] = '700';
        if (/\bitalic\b/.test(low)) m['font-style'] = 'italic';
      } else if (ORDER.indexOf(k) >= 0 || k.indexOf('background') === 0) {
        m[k] = v;
      }
    });
  }
  /** 元素样式叠加：inheritedStyle + 标签语义 + 内联 style 属性 → 新 style 串。 */
  function mergeInlineStyle(baseStyle, tag, styleAttr) {
    const m = styleMap(baseStyle);
    if (tag) tagSemantics(m, tag);
    if (styleAttr) applyDecls(m, styleAttr);
    return mapToStyle(m);
  }

  function runsOf(n) {
    if (!n) return [{ text: '' }];
    if (Array.isArray(n.runs)) return n.runs.map(r => Object.assign({}, r));
    return [{ text: typeof n.text === 'string' ? n.text : '' }];
  }
  function plain(runs) {
    let s = '';
    for (const r of runs) s += r.text || '';
    return s;
  }
  function runsLen(runs) { return plain(runs).length; }
  function sameRun(a, b) {
    return (a.style || '') === (b.style || '') && (a.href || '') === (b.href || '');
  }
  function mergeRuns(runs) {
    const out = [];
    for (const r of runs) {
      if (!r || !r.text) continue;
      const c = { text: r.text };
      if (r.style) c.style = r.style;
      if (r.href) c.href = r.href;
      if (out.length && sameRun(out[out.length - 1], c)) out[out.length - 1].text += c.text;
      else out.push(c);
    }
    return out;
  }
  function isPlainRun(r) { return !r.style && !r.href; }
  /** 规范化并写回节点：单一纯文本 run → n.text；否则 n.runs。 */
  function setRuns(n, runs) {
    const merged = mergeRuns(runs);
    if (!merged.length) { n.text = ''; delete n.runs; return; }
    if (merged.length === 1 && isPlainRun(merged[0])) { n.text = merged[0].text; delete n.runs; return; }
    delete n.text;
    n.runs = merged;
  }

  function sliceRuns(runs, a, b) {
    const out = [];
    let pos = 0;
    for (const r of runs) {
      const len = (r.text || '').length;
      const s = pos, e = pos + len;
      pos = e;
      if (e <= a || s >= b) continue;
      const from = Math.max(a, s) - s, to = Math.min(b, e) - s;
      if (to <= from) continue;
      const c = { text: r.text.slice(from, to) };
      if (r.style) c.style = r.style;
      if (r.href) c.href = r.href;
      out.push(c);
    }
    return out;
  }
  function spliceRuns(runs, a, b, insert) {
    return mergeRuns(sliceRuns(runs, 0, a).concat(insert || [], sliceRuns(runs, b, runsLen(runs))));
  }
  /** 对 [a,b) 范围内的 runs 应用 fn(runCopy, isCoveredWhole) → 返回新 run 或 null（不变） */
  function mapRange(runs, a, b, fn) {
    if (b <= a) return runs.map(r => Object.assign({}, r));
    const out = [];
    let pos = 0;
    for (const r of runs) {
      const len = (r.text || '').length;
      const s = pos, e = pos + len;
      pos = e;
      if (e <= a || s >= b) { out.push(Object.assign({}, r)); continue; }
      const from = Math.max(a, s) - s, to = Math.min(b, e) - s;
      if (from > 0) out.push(withText(r, r.text.slice(0, from)));
      const applied = fn(Object.assign({}, r, { text: r.text.slice(from, to) }));
      (applied || []).forEach(x => out.push(x));
      if (to < len) out.push(withText(r, r.text.slice(to)));
    }
    return mergeRuns(out);
  }
  function withText(r, text) {
    const c = { text };
    if (r.style) c.style = r.style;
    if (r.href) c.href = r.href;
    return c;
  }

  function props(run) {
    const m = styleMap(run.style);
    return {
      bold: isBoldWeight(m['font-weight']),
      italic: /italic|oblique/i.test(m['font-style'] || ''),
      underline: /underline/.test(m['text-decoration'] || ''),
      strike: /line-through/.test(m['text-decoration'] || ''),
      color: m['color'] || '',
      bg: m['background-color'] || '',
      size: m['font-size'] || '',
      family: m['font-family'] || '',
      spacing: m['letter-spacing'] || '',
      href: run.href || '',
      map: m
    };
  }
  function coveredRuns(runs, a, b) {
    const out = [];
    let pos = 0;
    for (const r of runs) {
      const len = (r.text || '').length, s = pos, e = pos + len;
      pos = e;
      if (e <= a || s >= b) continue;
      const from = Math.max(a, s) - s, to = Math.min(b, e) - s;
      if (to > from) out.push(r);
    }
    return out;
  }
  /** 切换粗体/斜体/下划线/删除线；返回新 runs。 */
  function toggleKind(runs, a, b, kind) {
    const cov = coveredRuns(runs, a, b).filter(r => (r.text || '').trim() !== '' || true);
    const allOn = cov.length > 0 && cov.every(r => props(r)[kind]);
    return mapRange(runs, a, b, r => {
      if (!r.text) return [r];
      const m = styleMap(r.style);
      if (kind === 'bold') { if (allOn) delete m['font-weight']; else m['font-weight'] = '700'; }
      else if (kind === 'italic') { if (allOn) delete m['font-style']; else m['font-style'] = 'italic'; }
      else if (kind === 'underline') { if (allOn) delDeco(m, 'underline'); else addDeco(m, 'underline'); }
      else if (kind === 'strike') { if (allOn) delDeco(m, 'line-through'); else addDeco(m, 'line-through'); }
      r.style = mapToStyle(m);
      if (!r.style) delete r.style;
      return [r];
    });
  }
  /** 设置/清除某样式属性（color/background-color/font-size/font-family/letter-spacing）。value 为空则清除。 */
  function setProp(runs, a, b, prop, value) {
    return mapRange(runs, a, b, r => {
      const m = styleMap(r.style);
      if (value == null || value === '') delete m[prop]; else m[prop] = value;
      r.style = mapToStyle(m);
      if (!r.style) delete r.style;
      return [r];
    });
  }
  function setLink(runs, a, b, href) {
    return mapRange(runs, a, b, r => {
      if (href) r.href = href; else delete r.href;
      return [r];
    });
  }
  function clearFormat(runs, a, b) {
    return mapRange(runs, a, b, r => { delete r.style; delete r.href; return [r]; });
  }
  function alignment(runs, a, b) {
    return { bold: coveredRuns(runs, a, b).length > 0 && coveredRuns(runs, a, b).every(r => props(r).bold), italic: coveredRuns(runs, a, b).length > 0 && coveredRuns(runs, a, b).every(r => props(r).italic), underline: coveredRuns(runs, a, b).length > 0 && coveredRuns(runs, a, b).every(r => props(r).underline), strike: coveredRuns(runs, a, b).length > 0 && coveredRuns(runs, a, b).every(r => props(r).strike) };
  }

  // ---------------- DOM 序列化 ----------------
  function addText(out, text, styleStr, href) {
    if (!text) return;
    if (!styleStr) styleStr = '';
    const prev = out[out.length - 1];
    if (prev && (prev.style || '') === styleStr && (prev.href || '') === (href || '')) { prev.text += text; return; }
    const r = { text };
    if (styleStr) r.style = styleStr;
    if (href) r.href = href;
    out.push(r);
  }
  /** 从 contenteditable 元素 DOM 序列化 runs。 */
  function serializeDom(el) {
    const out = [];
    function walk(node, styleStr, href) {
      if (node.nodeType === 3) { addText(out, node.nodeValue, styleStr, href); return; }
      if (node.nodeType !== 1) return;
      const tag = node.tagName.toLowerCase();
      if (tag === 'br') { addText(out, '\n', styleStr, href); return; }
      if (tag === 'div' || tag === 'p') {
        if (out.length && !/\n$/.test(out[out.length - 1].text)) addText(out, '\n', styleStr, href);
        for (let c = node.firstChild; c; c = c.nextSibling) walk(c, styleStr, href);
        return;
      }
      let st = styleStr, hr = href;
      if (tag !== 'span' && tag !== 'a' && tag !== 'font' && tag !== 'div') {
        const m = styleMap(styleStr);
        tagSemantics(m, tag);
        const own = node.getAttribute('style');
        if (own) applyDecls(m, own);
        st = mapToStyle(m);
      } else {
        const own = node.getAttribute('style');
        if (own) {
          const m = styleMap(styleStr);
          if (tag === 'font') { const c = node.getAttribute('color'); if (c) m['color'] = c; }
          applyDecls(m, own);
          st = mapToStyle(m);
        } else if (tag === 'font') {
          const c = node.getAttribute('color'); if (c) { const m = styleMap(styleStr); m['color'] = c; st = mapToStyle(m); }
        }
      }
      if (tag === 'a') hr = node.getAttribute('href') || href || '';
      for (let c = node.firstChild; c; c = c.nextSibling) walk(c, st, hr);
    }
    for (let c = el.firstChild; c; c = c.nextSibling) walk(c, '', '');
    // 去掉 WebKit 偶发的尾部换行占位（末尾单独 <br> 产生的多余 \n 保留内容真实换行，不裁剪）
    return mergeRuns(out.map(r => { const c = { text: r.text }; if (r.style) c.style = r.style; if (r.href) c.href = r.href; return c; }));
  }

  // ---------------- 渲染 ----------------
  function runsToDom(parent, runs, forHtml) {
    for (const r of runs) {
      if (!r.text) continue;
      const hasStyle = !!r.style, hasHref = !!r.href;
      let container = parent;
      let el = null;
      if (hasHref) {
        el = document.createElement('a');
        el.setAttribute('href', r.href);
        if (hasStyle) el.setAttribute('style', r.style);
        el.setAttribute('target', '_blank');
        el.setAttribute('rel', 'noopener noreferrer');
      } else if (hasStyle) {
        el = document.createElement('span');
        el.setAttribute('style', r.style);
      }
      if (el) { parent.appendChild(el); container = el; }
      if (forHtml) {
        const parts = r.text.split('\n');
        for (let i = 0; i < parts.length; i++) {
          if (i > 0) container.appendChild(document.createElement('br'));
          if (parts[i]) container.appendChild(document.createTextNode(parts[i]));
        }
      } else {
        container.appendChild(document.createTextNode(r.text));
      }
    }
  }
  function runsToHtml(runs) {
    let out = '';
    for (const r of runs) {
      if (!r.text) continue;
      let inner = '';
      const parts = r.text.split('\n');
      for (let i = 0; i < parts.length; i++) {
        if (i > 0) inner += '<br>';
        if (parts[i]) inner += esc(parts[i]);
      }
      if (r.href) out += '<a href="' + esc(r.href) + '"' + (r.style ? ' style="' + esc(r.style) + '"' : '') + '>' + inner + '</a>';
      else if (r.style) out += '<span style="' + esc(r.style) + '">' + inner + '</span>';
      else out += inner;
    }
    return out;
  }
  function runsToPlainHtml(text) {
    const parts = String(text == null ? '' : text).split('\n');
    let out = '';
    for (let i = 0; i < parts.length; i++) { if (i > 0) out += '<br>'; out += esc(parts[i]); }
    return out;
  }

  G.Runs = { ORDER, styleMap, mapToStyle, mergeInlineStyle, runsOf, plain, runsLen, mergeRuns, setRuns, sliceRuns, spliceRuns, mapRange, props, toggleKind, setProp, setLink, clearFormat, alignment, serializeDom, runsToDom, runsToHtml, runsToPlainHtml, tagSemantics };
})(window.G = window.G || {});
