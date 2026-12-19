'use strict';
/* 通用工具：DOM、转义、弹窗、菜单、样式串解析。 */
(function (G) {
  const $ = id => document.getElementById(id);
  const esc = s => String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  const uid = (() => {
    let c = 0;
    return (prefix) => (prefix || 'u') + Date.now().toString(36) + (++c).toString(36) + Math.floor(Math.random() * 1296).toString(36);
  })();
  const copy = o => JSON.parse(JSON.stringify(o));
  const isText = n => !!n && (typeof n.text === 'string' || Array.isArray(n.runs));
  const isImage = n => !!n && (typeof n.pic === 'string' || typeof n.remoteSrc === 'string' || n.missing === true);
  const nowStr = () => {
    const d = new Date();
    const p = x => String(x).padStart(2, '0');
    return p(d.getHours()) + ':' + p(d.getMinutes());
  };
  const dateStr = (d) => {
    d = d || new Date();
    const p = x => String(x).padStart(2, '0');
    return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + p(d.getHours()) + ':' + p(d.getMinutes());
  };
  const debounce = (fn, wait) => {
    let t = null;
    const wrapped = function () {
      const args = arguments, self = this;
      clearTimeout(t);
      t = setTimeout(() => { t = null; fn.apply(self, args); }, wait);
    };
    wrapped.cancel = () => { clearTimeout(t); t = null; };
    wrapped.flush = function () { if (t) { clearTimeout(t); t = null; fn.apply(this, arguments); } };
    return wrapped;
  };

  // ---------------- toast ----------------
  let toastTimer = null;
  function toast(text, bad, ms) {
    const t = $('toast');
    if (!t) return;
    t.textContent = text;
    t.classList.toggle('bad', !!bad);
    t.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { t.hidden = true; }, ms || 3200);
  }

  // ---------------- modal ----------------
  let modalStack = [];
  /**
   * modal({title, html, buttons:[{label, cls, act, onClick(api)->false|undefined}], wide, onOpen(api), onClose(), className})
   * onClick 返回 false 则不关闭。
   */
  function modal(opts) {
    const root = $('modalRoot');
    const wrap = document.createElement('div');
    wrap.className = 'modal-backdrop' + (opts.className ? ' ' + opts.className : '');
    const box = document.createElement('div');
    box.className = 'modal-box' + (opts.wide ? ' wide' : '') + (opts.xwide ? ' xwide' : '');
    const head = document.createElement('div');
    head.className = 'modal-head';
    head.innerHTML = '<h2>' + esc(opts.title || '') + '</h2><button class="icon-btn modal-x" aria-label="关闭">' + G.icon('x', 16) + '</button>';
    const body = document.createElement('div');
    body.className = 'modal-body';
    if (typeof opts.html === 'string') body.innerHTML = opts.html; else if (opts.html) body.appendChild(opts.html);
    const foot = document.createElement('div');
    foot.className = 'modal-foot';
    let closed = false;
    const api = {
      el: box, body, foot,
      close(result) {
        if (closed) return;
        closed = true;
        wrap.remove();
        modalStack = modalStack.filter(x => x !== api);
        if (opts.onClose) try { opts.onClose(result); } catch (e) { console.error(e); }
      },
      setBody(html) { if (typeof html === 'string') body.innerHTML = html; else { body.innerHTML = ''; body.appendChild(html); } },
      setFooter(html) { foot.innerHTML = html; }
    };
    const buttons = opts.buttons || [{ label: '知道了', cls: 'primary' }];
    buttons.forEach(bt => {
      const b = document.createElement('button');
      b.className = 'btn ' + (bt.cls || 'outline') + (bt.act ? ' act-' + bt.act : '');
      b.textContent = bt.label;
      if (bt.title) b.title = bt.title;
      b.addEventListener('click', () => {
        if (bt.onClick) {
          const r = bt.onClick(api);
          if (r === false) return;
        }
        api.close(bt.act || true);
      });
      foot.appendChild(b);
    });
    head.querySelector('.modal-x').addEventListener('click', () => api.close(null));
    wrap.addEventListener('mousedown', e => { if (e.target === wrap && opts.dismissable !== false) api.close(null); });
    box.appendChild(head); box.appendChild(body);
    if (opts.footer !== false) box.appendChild(foot);
    wrap.appendChild(box);
    root.appendChild(wrap);
    modalStack.push(api);
    if (opts.onOpen) try { opts.onOpen(api); } catch (e) { console.error(e); }
    return api;
  }

  function isModalOpen() { return modalStack.length > 0; }
  function closeTopModal() {
    if (!modalStack.length) return false;
    modalStack[modalStack.length - 1].close(null);
    return true;
  }
  function alertMsg(title, html) {
    return new Promise(res => modal({ title, html, onClose: res }));
  }
  function confirm(title, html, yesLabel, danger) {
    return new Promise(res => {
      modal({
        title, html,
        buttons: [
          { label: '取消', cls: 'outline', onClick: () => res(false) },
          { label: yesLabel || '确定', cls: danger ? 'danger solid' : 'primary', onClick: () => { res(true); } }
        ],
        onClose: (r) => { if (r === null || r === undefined) res(false); }
      });
    });
  }
  function prompt(title, label, value, opts) {
    opts = opts || {};
    return new Promise(res => {
      let done = false;
      const m = modal({
        title,
        html: '<label class="field-label">' + esc(label) + '</label>' + (opts.multiline
          ? '<textarea id="__promptInput" rows="' + (opts.rows || 4) + '" maxlength="' + (opts.maxlength || 2000) + '"></textarea>'
          : '<input id="__promptInput" type="text" maxlength="' + (opts.maxlength || 2000) + '">') + (opts.tip ? '<p class="tip">' + esc(opts.tip) + '</p>' : ''),
        buttons: [
          { label: '取消', cls: 'outline', onClick: () => { done = false; } },
          { label: opts.yes || '确定', cls: 'primary', onClick: (api) => { done = true; resolveVal(api); } }
        ],
        onOpen(api) {
          const input = api.body.querySelector('#__promptInput');
          input.value = value == null ? '' : value;
          setTimeout(() => { input.focus(); if (input.select) input.select(); }, 30);
          input.addEventListener('keydown', e => {
            if (e.key === 'Enter' && !opts.multiline && !e.isComposing) { e.preventDefault(); done = true; resolveVal(api); api.close('ok'); }
          });
        },
        onClose(r) { if (!done) res(null); }
      });
      function resolveVal(api) { res(api.body.querySelector('#__promptInput').value); }
      return m;
    });
  }
  /** options: [{value,label,desc,icon}] → Promise<value|null> */
  function choose(title, html, options, opts) {
    opts = opts || {};
    return new Promise(res => {
      let picked = null;
      const list = options.map((o, i) =>
        '<button class="choice" data-choice="' + i + '">' + (o.icon ? '<i>' + G.icon(o.icon, 19) + '</i>' : '') +
        '<span><b>' + esc(o.label) + '</b>' + (o.desc ? '<small>' + esc(o.desc) + '</small>' : '') + '</span></button>').join('');
      modal({
        title, html: (html ? '<div class="choices-intro">' + html + '</div>' : '') + '<div class="choices">' + list + '</div>',
        footer: false,
        wide: opts.wide,
        onOpen(api) {
          api.body.addEventListener('click', e => {
            const b = e.target.closest('[data-choice]');
            if (!b) return;
            picked = options[+b.dataset.choice].value;
            api.close(picked);
          });
        },
        onClose(r) { res(picked !== null ? picked : (r && r !== true ? r : null)); }
      });
    });
  }

  // ---------------- 下拉菜单 ----------------
  let menuClose = null;
  function closeMenus() {
    if (menuClose) { menuClose(); menuClose = null; }
  }
  /**
   * showMenu(anchorEl, items, opts)
   * item: {label, icon, shortcut, onClick, disabled, checked, separator:true, html}
   */
  function showMenu(anchorEl, items, opts) {
    opts = opts || {};
    closeMenus();
    const root = $('menuRoot');
    const menu = document.createElement('div');
    menu.className = 'menu-pop' + (opts.className ? ' ' + opts.className : '');
    items.forEach(it => {
      if (it.separator) { const hr = document.createElement('hr'); menu.appendChild(hr); return; }
      if (it.html) { const d = document.createElement('div'); d.className = 'menu-html'; d.innerHTML = it.html; menu.appendChild(d); return; }
      const b = document.createElement('button');
      b.className = 'menu-row' + (it.disabled ? ' disabled' : '') + (it.checked ? ' checked' : '');
      b.disabled = !!it.disabled;
      b.innerHTML = (it.icon ? '<i>' + G.icon(it.icon, 16) + '</i>' : '<i class="menu-ico-empty"></i>') +
        '<span class="menu-label">' + esc(it.label) + '</span>' +
        (it.checked ? '<i class="menu-check">' + G.icon('check', 14) + '</i>' : '') +
        (it.shortcut ? '<kbd>' + esc(it.shortcut) + '</kbd>' : '');
      b.addEventListener('click', ev => {
        ev.stopPropagation();
        if (it.disabled) return;
        if (!it.keepOpen) closeMenus();
        if (it.onClick) it.onClick(ev);
      });
      menu.appendChild(b);
    });
    root.appendChild(menu);
    // 定位
    const r = anchorEl.getBoundingClientRect ? anchorEl.getBoundingClientRect() : { left: opts.x || 0, bottom: opts.y || 0, top: opts.y || 0, right: opts.x || 0 };
    menu.style.visibility = 'hidden';
    const mw = menu.offsetWidth, mh = menu.offsetHeight;
    let x = opts.alignRight ? r.right - mw : r.left;
    let y = opts.submenu ? r.top - 6 : r.bottom + 6;
    x = Math.max(6, Math.min(window.innerWidth - mw - 8, x));
    if (y + mh > window.innerHeight - 8) y = Math.max(8, r.top - mh - 6);
    menu.style.left = x + 'px';
    menu.style.top = y + 'px';
    menu.style.visibility = 'visible';
    const closer = (e) => {
      if (e.type === 'mousedown' && menu.contains(e.target)) return;
      if (e.type === 'mousedown' && anchorEl.contains && anchorEl.contains(e.target)) return;
      closeMenus();
    };
    setTimeout(() => {
      document.addEventListener('mousedown', closer, true);
      window.addEventListener('blur', closer);
      window.addEventListener('resize', closer);
    }, 0);
    menuClose = () => {
      menu.remove();
      document.removeEventListener('mousedown', closer, true);
      window.removeEventListener('blur', closer);
      window.removeEventListener('resize', closer);
    };
  }

  // ---------------- 样式串工具（保序） ----------------
  const style = {
    parse(str) {
      const out = [];
      if (!str) return out;
      let cur = '', depth = 0, quote = '';
      const parts = [];
      for (let i = 0; i < str.length; i++) {
        const c = str[i];
        if (quote) { cur += c; if (c === quote) quote = ''; continue; }
        if (c === '"' || c === "'") { quote = c; cur += c; continue; }
        if (c === '(') depth++;
        else if (c === ')') depth = Math.max(0, depth - 1);
        if (c === ';' && depth === 0) { parts.push(cur); cur = ''; } else cur += c;
      }
      if (cur.trim()) parts.push(cur);
      for (const p of parts) {
        const i = p.indexOf(':');
        if (i <= 0) continue;
        const k = p.slice(0, i).trim().toLowerCase();
        const v = p.slice(i + 1).replace(/!important/g, '').trim();
        if (k && v) out.push([k, v]);
      }
      return out;
    },
    get(str, prop) {
      const p = style.parse(str);
      for (let i = p.length - 1; i >= 0; i--) if (p[i][0] === prop.toLowerCase()) return p[i][1];
      return '';
    },
    set(str, prop, value) {
      prop = prop.toLowerCase();
      const pairs = style.parse(str);
      const out = [];
      let done = false;
      for (const [k, v] of pairs) {
        if (k === prop) {
          if (!done) { if (value !== null && value !== undefined && value !== '') out.push([k, String(value)]); done = true; }
        } else out.push([k, v]);
      }
      if (!done && value !== null && value !== undefined && value !== '') out.push([prop, String(value)]);
      return style.serialize(out);
    },
    setMany(str, patch) {
      let s = str || '';
      for (const k in patch) s = style.set(s, k, patch[k]);
      return s;
    },
    remove(str, props) {
      let s = str || '';
      props.forEach(p => { s = style.set(s, p, null); });
      return s;
    },
    serialize(pairs) {
      return pairs.map(([k, v]) => k + ':' + v).join(';') + (pairs.length ? ';' : '');
    },
    equals(a, b) {
      const na = style.serialize(style.parse(a || '')).replace(/\s+/g, '').toLowerCase();
      const nb = style.serialize(style.parse(b || '')).replace(/\s+/g, '').toLowerCase();
      return na === nb;
    }
  };

  function parsePx(v) {
    if (v == null) return NaN;
    const m = String(v).trim().match(/^(-?[\d.]+)(px)?$/);
    return m ? parseFloat(m[1]) : NaN;
  }

  /** 取字数值：优先内联样式，其次计算样式。 */
  function cssPx(el, prop) {
    if (!el) return NaN;
    const inline = style.get(el.getAttribute('style') || '', prop);
    if (inline) { const n = parsePx(inline); if (!isNaN(n)) return n; }
    try { return parseFloat(getComputedStyle(el)[prop]); } catch (e) { return NaN; }
  }

  function formatSize(n) {
    n = +n || 0;
    if (n < 1024) return n + ' B';
    if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB';
    return (n / 1024 / 1024).toFixed(2) + ' MB';
  }
  G.formatSize = formatSize;
  G.util = { $, esc, uid, copy, isText, isImage, nowStr, dateStr, debounce, toast, modal, isModalOpen, closeTopModal, alertMsg, confirm, prompt, choose, showMenu, closeMenus, style, parsePx, cssPx, formatSize };
  G.$ = $; G.esc = esc; G.uid = uid; G.copy = copy; G.isText = isText; G.isImage = isImage;
})(window.G = window.G || {});
