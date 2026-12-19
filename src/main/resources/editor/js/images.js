'use strict';
/* 图片操作：插入 / 替换 / 删除 / 换位 / 尺寸 / 说明 / 缺失图重关联与下载 / 裁剪旋转 / 压缩。 */
(function (G) {
  const U = G.util, S = U.style, R = G.Runs;

  function active() { return G.App.active(); }
  function stripExt(name) { return String(name || '').replace(/\.[^.]+$/, ''); }

  function addAsset(doc, meta) {
    if (!meta || !meta.id) return null;
    doc.assets[meta.id] = meta;
    return meta;
  }
  /** 文档是否处于当前活动标签 */
  function isActive(doc) { return !!(G.App && G.App.activeId === doc.id); }
  /** 仅重绘当前活动文档；后台文档只更新模型/索引，切回标签时再整体渲染 */
  function renderDoc(doc) {
    if (isActive(doc)) { G.Render.renderAll(doc); return true; }
    G.Model.index(doc);
    return false;
  }
  function photoStyle(cover) {
    return 'display:block;width:100%;height:auto;border-radius:' + (cover ? 0 : 6) + 'px;';
  }
  function newNode(doc, tag) {
    const n = { id: G.Model.newNodeId(doc, 'n'), tag: tag };
    return n;
  }

  // ---------------- 请求宿主选择图片（票据与目标位置由 G.Bridge.imageRequest 记录） ----------------
  function requestInsert(doc, targetId) {
    G.Bridge.requestInsertImages(doc.docId, targetId == null ? (doc.selected || '') : targetId);
  }
  function requestReplace(doc, n) {
    if (n) G.Bridge.requestImage(doc.docId, 'replace', n.id);
  }

  function placementFor(doc, targetId, chapter) {
    let i = targetId && doc.nodes.has(targetId) ? doc.chapOf.get(targetId) : (chapter == null ? (G.App.activeChapter || 0) : chapter);
    let ctx = doc.chapters[i];
    const block = targetId && doc.nodes.has(targetId) ? G.Model.blockFor(doc, targetId) : null;
    if (!ctx || ctx.tag === 'cover') {
      const j = doc.chapters.findIndex(c => c.tag !== 'cover');
      if (j >= 0) return { ctx: doc.chapters[j], i: j, at: 0 };
      return { ctx: doc.chapters[0], i: 0, at: doc.chapters[0].kids ? doc.chapters[0].kids.length : 0 };
    }
    return { ctx, i, at: block ? ctx.kids.indexOf(block) + 1 : ctx.kids.length };
  }

  function insertImageNodes(doc, metas, targetId, chapter) {
    if (!metas || !metas.length) return;
    metas.forEach(m => addAsset(doc, m));
    G.Model.remember(doc);
    const place = placementFor(doc, targetId, chapter);
    let at = Math.max(0, Math.min(place.at, place.ctx.kids.length));
    let lastId = null;
    for (const meta of metas) {
      const photo = newNode(doc, 'img');
      photo.style = photoStyle(false);
      photo.pic = meta.id;
      photo.alt = stripExt(meta.origName || meta.name || '');
      const wrap = newNode(doc, 'section');
      wrap.style = 'margin:22px 0;';
      wrap.kids = [photo];
      place.ctx.kids.splice(at, 0, wrap);
      at++;
      lastId = photo.id;
    }
    doc.selected = lastId; doc.multi = [];
    if (renderDoc(doc)) G.reveal(lastId);
    G.Model.changed(doc, 'structure');
  }

  function replaceImage(doc, n, meta) {
    addAsset(doc, meta);
    G.Model.remember(doc);
    n.pic = meta.id;
    delete n.missing; delete n.remoteSrc; delete n.missingName; delete n.crop; delete n.origPic;
    if (!n.alt || n.alt === n.missingName) n.alt = stripExt(meta.origName || meta.name || '');
    doc.selected = n.id;
    renderDoc(doc);
    G.Model.changed(doc, 'structure');
    U.toast('图片已替换');
  }

  function setCover(doc, meta) {
    addAsset(doc, meta);
    G.Model.remember(doc);
    const photo = newNode(doc, 'img');
    photo.style = photoStyle(true);
    photo.pic = meta.id;
    photo.alt = doc.title || stripExt(meta.origName || '');
    if (doc.chapters[0] && doc.chapters[0].tag === 'cover') {
      doc.chapters[0].kids = [photo];
    } else {
      const cover = { id: G.Model.newNodeId(doc, 'ch'), tag: 'cover', name: '题图', style: '', kids: [photo] };
      doc.chapters.unshift(cover);
    }
    doc.selected = photo.id; doc.multi = [];
    renderDoc(doc);
    G.Model.changed(doc, 'structure');
    U.toast('题图已更新');
  }

  function relinkImage(doc, nodeId, meta) {
    const n = doc.nodes.get(nodeId);
    if (!n) return;
    addAsset(doc, meta);
    G.Model.remember(doc);
    n.pic = meta.id;
    delete n.missing; delete n.remoteSrc; delete n.missingName;
    if (!n.alt) n.alt = stripExt(meta.origName || meta.name || '');
    doc.selected = n.id;
    renderDoc(doc);
    G.Model.changed(doc, 'structure');
    U.toast('已重新关联本地图片');
  }

  /** Java 回调：用户选择了图片或粘贴了截图。doc 为发起请求的文档；targetId/chapter 为请求时记录的插入位置。 */
  function onImageChosen(doc, action, meta, targetId, chapter) {
    if (!doc) return;
    if (!meta || !meta.id) return;
    if (action && action.indexOf('relink:') === 0) { relinkImage(doc, action.slice(7), meta); return; }
    if (action === 'replace') {
      const tgt = doc.nodes.get(targetId || doc.selected);
      if (tgt && G.isImage(tgt)) replaceImage(doc, tgt, meta);
      else if (isActive(doc)) U.toast('找不到要替换的图片（可能已被删除）', true);
      return;
    }
    if (action === 'newCover') { setCover(doc, meta); return; }
    if (action === 'paste' || action === 'addPic' || action === 'insertAt' || action === 'library') {
      insertImageNodes(doc, [meta], targetId || doc.selected, chapter);
      if (action === 'paste') U.toast('已粘贴图片');
      return;
    }
  }
  function onImagesChosen(doc, action, metas, targetId, chapter) {
    if (!doc || !metas || !metas.length) return;
    insertImageNodes(doc, metas, targetId || doc.selected, chapter);
    U.toast('已插入 ' + metas.length + ' 张图片');
  }

  /**
   * Java 回调：网络图片下载结果。payload 为 {ok:true, meta} 或 {ok:false, error}
   * 批量下载优化：整批只记一条撤销快照；活动文档只局部替换对应图片节点（不整篇重建）；后台文档仅更新模型。
   */
  function onRemoteImage(doc, nodeId, payload) {
    if (!doc) return;
    const n = doc.nodes.get(nodeId);
    if (!n || !payload) return;
    if (payload.ok && payload.meta) {
      addAsset(doc, payload.meta);
      if (!doc._remoteBatchActive) { G.Model.remember(doc); doc._remoteBatchActive = true; }
      n.pic = payload.meta.id;
      delete n.remoteSrc; delete n.missing; delete n.missingName;
      if (!n.alt) n.alt = stripExt(payload.meta.origName || payload.meta.name || '');
      G.Model.index(doc);
      if (isActive(doc) && doc.state.mode === 'edit') {
        const el = G.Render.redrawLeaf(doc, n, 'edit');
        if (!el) G.Render.renderAll(doc);
      }
      G.Model.changed(doc, 'assets');
    } else {
      U.toast('图片下载失败：' + (payload.error || '网络不可用'), true, 4500);
    }
  }
  /** Java 回调：一批网络图片处理完成时收尾（合并刷新一次界面，结束本次撤销批次） */
  function onRemoteDone(doc, ok, fail) {
    if (!doc) return;
    doc._remoteBatchActive = false;
    if (isActive(doc)) {
      G.Render.renderAll(doc);
      if (G.Panels) { G.Panels.drawOutline(); G.Panels.drawGallery(); }
    } else {
      G.Model.index(doc);
    }
  }

  // ---------------- 缺失图片交互 ----------------
  function onMissingClick(doc, nodeId) {
    const n = doc.nodes.get(nodeId);
    if (!n || !G.isImage(n)) return;
    const name = n.missingName || n.alt || '';
    if (n.remoteSrc) {
      U.choose('网络图片尚未下载', '<p class="tip">来源：' + U.esc(n.remoteSrc) + '</p><p class="tip">下载需要联网，软件不会自动上传任何内容。</p>', [
        { value: 'download', label: '下载并本地化', desc: '联网下载这张图片并保存进工程', icon: 'download' },
        { value: 'relink', label: '重新关联本地图片', desc: '从电脑中选择这张图片（离线可用）', icon: 'folderOpen' },
        { value: 'remove', label: '移除这张图片', desc: '从文章中删除占位', icon: 'trash' }
      ]).then(v => {
        if (v === 'download') G.Bridge.downloadRemoteImages(doc.docId, JSON.stringify([{ nodeId: n.id, src: n.remoteSrc }]));
        else if (v === 'relink') G.Bridge.relinkImage(doc.docId, n.id);
        else if (v === 'remove') { doc.selected = n.id; G.Cmd.run('removeNode'); }
      });
      return;
    }
    U.choose('图片缺失', '<p class="tip">原引用：' + U.esc(name) + '</p>', [
      { value: 'relink', label: '重新关联本地图片', desc: '从电脑中选择对应的图片文件', icon: 'folderOpen' },
      { value: 'remove', label: '移除这张图片', desc: '从文章中删除占位', icon: 'trash' }
    ]).then(v => {
      if (v === 'relink') G.Bridge.relinkImage(doc.docId, n.id);
      else if (v === 'remove') { doc.selected = n.id; G.Cmd.run('removeNode'); }
    });
  }

  // ---------------- 换位 / 排序 ----------------
  function swapPics(doc, idA, idB) {
    const a = doc.nodes.get(idA), b = doc.nodes.get(idB);
    if (!a || !b || a === b || !G.isImage(a) || !G.isImage(b)) return;
    G.Model.remember(doc);
    ['pic', 'alt', 'remoteSrc', 'missing', 'missingName', 'crop', 'origPic'].forEach(k => {
      const t = a[k]; a[k] = b[k]; b[k] = t;
      if (a[k] === undefined) delete a[k];
      if (b[k] === undefined) delete b[k];
    });
    if (renderDoc(doc)) G.reveal(idB);
    G.Model.changed(doc, 'structure');
    U.toast('两张图片已换位，文字保留在原处。');
  }

  // ---------------- 样式调整 ----------------
  function patchStyle(doc, n, patch, rerender) {
    if (!n || !G.isImage(n)) return;
    const next = S.setMany(n.style || '', patch);
    if (next === n.style) return;
    G.Model.remember(doc);
    n.style = next;
    if (isActive(doc)) {
      if (G.Edit.leaf(n.id)) G.Render.redrawLeaf(doc, n, 'edit');
      else G.Render.renderAll(doc); /* 占位图需整页重绘 */
    } else G.Model.index(doc);
    G.Model.changed(doc, 'structure');
    return true;
  }
  function setWidthPercent(doc, n, pct) {
    pct = Math.max(10, Math.min(100, Math.round(pct)));
    const patch = { width: pct + '%', height: 'auto' };
    if (pct < 100) { patch['margin-left'] = 'auto'; patch['margin-right'] = 'auto'; }
    else { patch['margin-left'] = null; patch['margin-right'] = null; }
    patchStyle(doc, n, patch);
  }
  function setWidthPx(doc, n, px) {
    px = Math.max(40, Math.min(2000, Math.round(px)));
    patchStyle(doc, n, { width: px + 'px', 'max-width': '100%', height: 'auto', 'margin-left': 'auto', 'margin-right': 'auto' });
  }
  function setAlt(doc, n, alt) {
    if (!n || n.alt === alt) return;
    if (!n.altDirty && !doc.altRemember) { G.Model.remember(doc, 'alt:' + n.id); doc.altRemember = true; }
    n.alt = alt;
    G.Model.changed(doc, 'meta');
    if (G.Panels) G.Panels.drawGallery();
  }

  // ---------------- 原图查看 ----------------
  function viewOriginal(doc, n) {
    if (!n || !n.pic) return;
    const meta = G.Model.assetMeta(doc, n.pic);
    const box = G.$('lightbox');
    box.innerHTML = '<div class="lightbox-inner"><img src="' + G.Model.assetUrl(doc, n.pic) + '" alt="' + U.esc(n.alt || '') + '">' +
      '<div class="lightbox-bar"><span>' + (meta ? meta.width + ' × ' + meta.height + ' px · ' + U.esc(meta.mime || '') + ' · ' + G.formatSize(meta.size) : '') + '</span>' +
      '<button class="btn outline" data-lb="close">关闭 (Esc)</button></div></div>';
    box.hidden = false;
    box.onclick = (e) => { if (e.target === box || e.target.dataset.lb === 'close') box.hidden = true; };
  }

  // ---------------- 裁剪 / 旋转（非破坏性：派生新资源，保留原图） ----------------
  async function openCropDialog(doc, n) {
    if (!n || !n.pic) return;
    const meta = G.Model.assetMeta(doc, n.pic);
    const origId = n.origPic || n.pic;
    const origMeta = G.Model.assetMeta(doc, origId) || meta;
    let crop = { l: 0, t: 0, r: 0, b: 0, rot: 0 };
    try { if (n.crop) crop = Object.assign(crop, JSON.parse(n.crop)); } catch (e) { }
    const url = G.Model.assetUrl(doc, origId);
    let previewRot = crop.rot || 0;
    function html() {
      return '<div class="crop-wrap"><div class="crop-stage"><div class="crop-frame" id="cropFrame"><img id="cropImg" src="' + url + '" alt=""></div></div>' +
        '<div class="crop-controls">' +
        '<div class="row"><label>左 %</label><input type="range" id="cropL" min="0" max="60" value="' + Math.round(crop.l * 100) + '"><span id="vL">' + Math.round(crop.l * 100) + '</span></div>' +
        '<div class="row"><label>右 %</label><input type="range" id="cropR" min="0" max="60" value="' + Math.round(crop.r * 100) + '"><span id="vR">' + Math.round(crop.r * 100) + '</span></div>' +
        '<div class="row"><label>上 %</label><input type="range" id="cropT" min="0" max="60" value="' + Math.round(crop.t * 100) + '"><span id="vT">' + Math.round(crop.t * 100) + '</span></div>' +
        '<div class="row"><label>下 %</label><input type="range" id="cropB" min="0" max="60" value="' + Math.round(crop.b * 100) + '"><span id="vB">' + Math.round(crop.b * 100) + '</span></div>' +
        '<div class="row"><label>旋转</label><button class="btn outline" data-rot="-90">' + G.icon('rotate', 15) + ' 逆时针 90°</button><button class="btn outline" data-rot="90">' + G.icon('rotate', 15) + ' 顺时针 90°</button><span id="rotInfo">' + ((crop.rot % 360) + 360) % 360 + '°</span></div>' +
        '<p class="tip">裁剪与旋转不会修改原始图片资源，可随时恢复原图。当前原图 ' + origMeta.width + ' × ' + origMeta.height + ' px</p>' +
        '<div class="row"><button class="btn outline" id="cropReset">恢复原图</button></div>' +
        '</div></div>';
    }
    const m = U.modal({
      title: '裁剪与旋转', wide: true, html: html(),
      buttons: [
        { label: '取消', cls: 'outline' },
        { label: '应用', cls: 'primary', onClick: async (api) => {
            if (!crop.l && !crop.t && !crop.r && !crop.b && !((crop.rot % 360) + 360) % 360) {
              if (n.origPic) { G.Model.remember(doc); n.pic = n.origPic; delete n.origPic; delete n.crop; renderDoc(doc); G.Model.changed(doc, 'structure'); }
              return;
            }
            const res = G.Bridge.cropAsset(doc.docId, origId, crop.l, crop.t, crop.r, crop.b, ((crop.rot % 360) + 360) % 360, 'crop');
            if (!res || !res.id) { U.toast('裁剪失败', true); return false; }
            addAsset(doc, res);
            G.Model.remember(doc);
            if (!n.origPic) n.origPic = origId;
            n.pic = res.id;
            n.crop = JSON.stringify(crop);
            renderDoc(doc);
            G.Model.changed(doc, 'structure');
            U.toast('已应用裁剪 / 旋转（原图已保留）');
          } }
      ],
      onOpen(api) {
        const img = api.body.querySelector('#cropImg');
        const frame = api.body.querySelector('#cropFrame');
        function upd() {
          const l = crop.l, r = crop.r, t = crop.t, b = crop.b;
          img.style.clipPath = 'inset(' + (t * 100) + '% ' + (r * 100) + '% ' + (b * 100) + '% ' + (l * 100) + '%)';
          img.style.webkitClipPath = img.style.clipPath;
          img.style.transform = 'rotate(' + previewRot + 'deg)';
          api.body.querySelector('#vL').textContent = Math.round(l * 100);
          api.body.querySelector('#vR').textContent = Math.round(r * 100);
          api.body.querySelector('#vT').textContent = Math.round(t * 100);
          api.body.querySelector('#vB').textContent = Math.round(b * 100);
          api.body.querySelector('#rotInfo').textContent = ((previewRot % 360) + 360) % 360 + '°';
        }
        ['l', 'r', 't', 'b'].forEach(k => {
          const inp = api.body.querySelector('#crop' + k.toUpperCase());
          inp.addEventListener('input', () => {
            crop[k] = (+inp.value) / 100;
            // 保证两侧之和不超过 90%
            if (k === 'l') crop.r = Math.min(crop.r, Math.max(0, 0.9 - crop.l));
            if (k === 'r') crop.l = Math.min(crop.l, Math.max(0, 0.9 - crop.r));
            if (k === 't') crop.b = Math.min(crop.b, Math.max(0, 0.9 - crop.t));
            if (k === 'b') crop.t = Math.min(crop.t, Math.max(0, 0.9 - crop.b));
            upd();
          });
        });
        api.body.querySelectorAll('[data-rot]').forEach(b => b.addEventListener('click', () => { previewRot = (previewRot + (+b.dataset.rot) + 360) % 360; crop.rot = previewRot; upd(); }));
        api.body.querySelector('#cropReset').addEventListener('click', () => { crop = { l: 0, t: 0, r: 0, b: 0, rot: 0 }; previewRot = 0; ['L', 'R', 'T', 'B'].forEach(k => { api.body.querySelector('#crop' + k).value = 0; }); upd(); });
        upd();
      }
    });
    return m;
  }

  async function compressImage(doc, n) {
    if (!n || !n.pic) return;
    const meta = G.Model.assetMeta(doc, n.pic);
    if (!meta) return;
    if (meta.mime === 'image/gif') { U.toast('GIF 动图保持原样，不进行有损压缩。'); return; }
    const srcId = n.origPic || n.pic;
    const srcMeta = G.Model.assetMeta(doc, srcId) || meta;
    const m = U.modal({
      title: '压缩图片',
      html: '<p class="tip">当前图片：' + srcMeta.width + ' × ' + srcMeta.height + ' px，' + G.formatSize(srcMeta.size) + '。压缩会生成派生副本并保留原图，可随时恢复。GIF 动图不压缩。</p>' +
        '<div class="row"><label>JPEG 质量</label><input type="range" id="cmpQ" min="40" max="95" value="80"><span id="cmpQv">80%</span></div>',
      buttons: [{ label: '取消', cls: 'outline' }, { label: '压缩', cls: 'primary', onClick: (api) => {
          const q = (+api.body.querySelector('#cmpQ').value) / 100;
          const res = G.Bridge.compressAsset(doc.docId, srcId, q);
          if (!res || !res.id) { U.toast('压缩失败', true); return; }
          addAsset(doc, res);
          G.Model.remember(doc);
          if (!n.origPic) n.origPic = srcId;
          n.pic = res.id;
          renderDoc(doc);
          G.Model.changed(doc, 'structure');
          U.toast('已压缩：' + G.formatSize(srcMeta.size) + ' → ' + G.formatSize(res.size) + '（原图已保留）');
        } }],
      onOpen(api) {
        const q = api.body.querySelector('#cmpQ');
        q.addEventListener('input', () => { api.body.querySelector('#cmpQv').textContent = q.value + '%'; });
      }
    });
    return m;
  }
  function restoreOriginal(doc, n) {
    if (!n || !n.origPic) { U.toast('当前图片没有派生编辑记录'); return; }
    G.Model.remember(doc);
    n.pic = n.origPic; delete n.origPic; delete n.crop;
    renderDoc(doc);
    G.Model.changed(doc, 'structure');
    U.toast('已恢复为原图');
  }

  // ---------------- 拖拽换位（WebView 内部 HTML5 DnD） ----------------
  let dragging = null;
  function dragAt(e) {
    if (!e.target || !e.target.closest) return null;
    return e.target.closest('#thumbs button[data-id], #paper img[data-key]');
  }
  function bindDnD() {
    document.addEventListener('dragstart', e => {
      const doc = active();
      if (!doc || doc.state.mode === 'read') return;
      const t = dragAt(e);
      if (!t) return;
      dragging = t.dataset.key || t.dataset.id;
      try {
        e.dataTransfer.effectAllowed = 'move';
        e.dataTransfer.setData('text/plain', 'genesis-photo');
      } catch (err) { }
    });
    document.addEventListener('dragend', () => { dragging = null; clearOver(); });
    function clearOver() { document.querySelectorAll('.over').forEach(el => el.classList.remove('over')); }
    document.addEventListener('dragover', e => {
      if (dragging == null) return;
      const t = dragAt(e);
      if (t) { e.preventDefault(); clearOver(); t.classList.add('over'); try { e.dataTransfer.dropEffect = 'move'; } catch (err) { } }
    });
    document.addEventListener('dragleave', e => { const t = dragAt(e); if (t) t.classList.remove('over'); });
    document.addEventListener('drop', e => {
      if (dragging == null) return;
      e.preventDefault();
      clearOver();
      const doc = active();
      const t = dragAt(e);
      const src = dragging;
      dragging = null;
      if (!doc || doc.state.mode === 'read' || !t) return;
      const id = t.dataset.key || t.dataset.id;
      if (id && id !== src) swapPics(doc, src, id);
    });
  }

  function command(doc, name, arg) {
    const n = doc.nodes.get(doc.selected);
    switch (name) {
      case 'imgResetDerived': restoreOriginal(doc, n); return true;
      case 'imgCrop': openCropDialog(doc, n); return true;
      case 'imgCompress': compressImage(doc, n); return true;
      case 'imgViewOriginal': viewOriginal(doc, n); return true;
      default: return false;
    }
  }

  G.Images = { requestInsert, requestReplace, insertImageNodes, onImageChosen, onImagesChosen, onRemoteImage, onMissingClick, swapPics, patchStyle, setWidthPercent, setWidthPx, setAlt, viewOriginal, openCropDialog, compressImage, restoreOriginal, addAsset, replaceImage, setCover, relinkImage, bindDnD, command, stripExt, photoStyle, onRemoteDone, isActive };
})(window.G = window.G || {});
