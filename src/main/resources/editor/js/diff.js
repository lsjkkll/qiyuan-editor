'use strict';
/* 文本差异（段落级 + 段内字符级），用于版本对比与 AI 润色对比。 */
(function (G) {
  const esc = G.esc;

  // 经典 LCS 动态规划；n*m 过大时退化为前缀/后缀裁剪 + 直接替换
  function lcsOps(a, b, eq) {
    const n = a.length, m = b.length;
    if (!n && !m) return [];
    if (!n) return b.map(x => ({ t: 'ins', v: x }));
    if (!m) return a.map(x => ({ t: 'del', v: x }));
    if (n * m > 3000000) {
      let p = 0; while (p < n && p < m && eq(a[p], b[p])) p++;
      let s = 0; while (s < n - p && s < m - p && eq(a[n - 1 - s], b[m - 1 - s])) s++;
      const out = [];
      for (let i = 0; i < p; i++) out.push({ t: 'eq', v: a[i] });
      for (let i = p; i < n - s; i++) out.push({ t: 'del', v: a[i] });
      for (let i = p; i < m - s; i++) out.push({ t: 'ins', v: b[i] });
      for (let i = n - s; i < n; i++) out.push({ t: 'eq', v: a[i] });
      return out;
    }
    // dp 用 Uint32Array 压缩内存
    const W = m + 1;
    const dp = new Uint32Array((n + 1) * W);
    for (let i = n - 1; i >= 0; i--) {
      for (let j = m - 1; j >= 0; j--) {
        dp[i * W + j] = eq(a[i], b[j]) ? dp[(i + 1) * W + j + 1] + 1 : Math.max(dp[(i + 1) * W + j], dp[i * W + j + 1]);
      }
    }
    const out = [];
    let i = 0, j = 0;
    while (i < n && j < m) {
      if (eq(a[i], b[j])) { out.push({ t: 'eq', v: a[i] }); i++; j++; }
      else if (dp[(i + 1) * W + j] >= dp[i * W + j + 1]) { out.push({ t: 'del', v: a[i] }); i++; }
      else { out.push({ t: 'ins', v: b[j] }); j++; }
    }
    while (i < n) out.push({ t: 'del', v: a[i++] });
    while (j < m) out.push({ t: 'ins', v: b[j++] });
    return out;
  }

  /** 段落序列对比：返回 [{t:'eq'|'del'|'ins', v}] */
  function diffLines(aText, bText) {
    const A = String(aText || '').replace(/\r\n/g, '\n').split('\n');
    const B = String(bText || '').replace(/\r\n/g, '\n').split('\n');
    return lcsOps(A, B, (x, y) => x === y);
  }

  /** 字符级对比（按字/词粗粒度），返回 [{t, text}] */
  function diffChars(a, b) {
    a = String(a || ''); b = String(b || '');
    if (a === b) return [{ t: 'eq', text: a }];
    if (a.length + b.length > 4000) {
      const out = [];
      // 公共前后缀
      let p = 0; while (p < a.length && p < b.length && a[p] === b[p]) p++;
      let s = 0; while (s < a.length - p && s < b.length - p && a[a.length - 1 - s] === b[b.length - 1 - s]) s++;
      if (p) out.push({ t: 'eq', text: a.slice(0, p) });
      if (a.length - p - s > 0) out.push({ t: 'del', text: a.slice(p, a.length - s) });
      if (b.length - p - s > 0) out.push({ t: 'ins', text: b.slice(p, b.length - s) });
      if (s) out.push({ t: 'eq', text: a.slice(a.length - s) });
      return out;
    }
    const A = Array.from(a), B = Array.from(b);
    const ops = lcsOps(A, B, (x, y) => x === y);
    const out = [];
    ops.forEach(o => {
      const t = o.t === 'eq' ? 'eq' : o.t;
      const last = out[out.length - 1];
      if (last && last.t === t) last.text += o.v; else out.push({ t, text: o.v });
    });
    return out;
  }

  function inlineHtml(ops) {
    return ops.map(o => o.t === 'eq' ? esc(o.text) : (o.t === 'ins' ? '<ins>' + esc(o.text) + '</ins>' : '<del>' + esc(o.text) + '</del>')).join('');
  }

  /** 生成统一的 HTML 差异视图（段落级，尽量配对修改段落做字符级着色） */
  function diffHtml(oldText, newText) {
    const lines = diffLines(oldText, newText);
    let html = '', adds = 0, dels = 0, i = 0;
    while (i < lines.length) {
      const op = lines[i];
      if (op.t === 'eq') {
        if (op.v.trim() !== '' || true) html += '<div class="dl eq"><span class="dl-sign"> </span><span class="dl-no"></span><span class="dl-text">' + (op.v === '' ? '&nbsp;' : esc(op.v)) + '</span></div>';
        i++; continue;
      }
      // 收集连续的 del / ins 块
      const d = [], n = [];
      while (i < lines.length && lines[i].t !== 'eq') {
        if (lines[i].t === 'del') d.push(lines[i].v); else n.push(lines[i].v);
        i++;
      }
      dels += d.length; adds += n.length;
      // 配对：逐行配对做字符级差异；多出的行单独显示
      const pairs = Math.min(d.length, n.length);
      for (let k = 0; k < d.length; k++) {
        if (k < n.length) {
          const a = d[k], b = n[k];
          const chars = diffChars(a, b);
          const delPart = chars.filter(c => c.t !== 'ins').map(c => c.t === 'del' ? '<del>' + esc(c.text) + '</del>' : esc(c.text)).join('');
          const insPart = chars.filter(c => c.t !== 'del').map(c => c.t === 'ins' ? '<ins>' + esc(c.text) + '</ins>' : esc(c.text)).join('');
          html += '<div class="dl del"><span class="dl-sign">−</span><span class="dl-no"></span><span class="dl-text">' + (delPart || '&nbsp;') + '</span></div>';
          html += '<div class="dl ins"><span class="dl-sign">+</span><span class="dl-no"></span><span class="dl-text">' + (insPart || '&nbsp;') + '</span></div>';
        } else {
          html += '<div class="dl del"><span class="dl-sign">−</span><span class="dl-no"></span><span class="dl-text">' + (a === '' ? '&nbsp;' : esc(a)) + '</span></div>';
        }
      }
      for (let k = pairs; k < n.length; k++) {
        html += '<div class="dl ins"><span class="dl-sign">+</span><span class="dl-no"></span><span class="dl-text">' + (n[k] === '' ? '&nbsp;' : esc(n[k])) + '</span></div>';
      }
    }
    return { html, adds, dels };
  }

  G.Diff = { diffLines, diffChars, inlineHtml, diffHtml };
})(window.G = window.G || {});
