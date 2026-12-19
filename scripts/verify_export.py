# -*- coding: utf-8 -*-
"""独立浏览器验证导出的单文件 HTML（离线、多种手机宽度）。"""
import sys, json, os, pathlib
from playwright.sync_api import sync_playwright

# 用法：python scripts/verify_export.py <导出输出目录>
# 目录中应包含：单文件 HTML（*.html）、HTML + 素材文件夹（*_HTML/index.html）。
# 依赖：pip install playwright pillow && playwright install chromium（或本机已安装 Chrome / Edge）。
out_dir = pathlib.Path(sys.argv[1]).resolve()
htmls = sorted([p for p in out_dir.glob("*.html") if "_HTML" not in p.name and "粘贴用正文" not in p.name and "预览" not in p.name])
if not htmls:
    raise SystemExit("未找到导出的单文件 HTML")
html_file = htmls[0]
folder_candidates = list(out_dir.glob("*_HTML/index.html"))
folder_index = folder_candidates[0] if folder_candidates else None
result = {"html": str(html_file), "pages": {}}

with sync_playwright() as p:
    # 找可用浏览器：优先 Chrome，其次 Edge
    browser = None
    for kw in ({"channel": "chrome"}, {"channel": "msedge"}, {}):
        try:
            browser = p.chromium.launch(headless=True, **kw)
            result["browser"] = str(kw) or "bundled"
            break
        except Exception as e:
            last = e
    if browser is None:
        raise last
    ctx = browser.new_context(offline=True, viewport={"width": 390, "height": 844}, device_scale_factor=2)
    page = ctx.new_page()
    errors = []
    page.on("console", lambda m: errors.append(m.text) if m.type in ("error",) else None)
    page.on("pageerror", lambda e: errors.append(str(e)))
    page.on("requestfailed", lambda r: errors.append("REQFAIL " + r.url[:80]))

    for w in (320, 375, 390, 414, 430, 680):
        page.set_viewport_size({"width": w, "height": 844})
        page.goto(html_file.as_uri(), wait_until="load")
        page.wait_for_timeout(400)
        info = page.evaluate("""() => {
            const imgs = Array.from(document.images);
            const paras = Array.from(document.querySelectorAll('main p'));
            const p315 = paras.find(p => p.textContent.trim().startsWith('本次比赛采用环形赛道'));
            const rows = Array.from(document.querySelectorAll('main tbody tr'));
            const scripts = document.querySelectorAll('script, iframe, object, embed, button, input, select, textarea, form').length;
            return {
                imgs: imgs.length,
                imgsLoaded: imgs.filter(i => i.complete && i.naturalWidth > 0).length,
                scrollW: document.documentElement.scrollWidth,
                innerW: window.innerWidth,
                bodyScrollW: document.body.scrollWidth,
                p315: p315 ? p315.textContent.replace(/\\s+/g, '').length : 0,
                rows: rows.length,
                teamLast: rows.length ? rows[rows.length - 1].children[0].textContent.trim() : '',
                hasSignature: document.body.innerText.includes('刘时嘉'),
                hasQrAlt: imgs.some(i => (i.alt || '').includes('二维码')),
                scripts,
                title: document.title,
                textLen: document.body.innerText.length,
                externalReq: performance.getEntriesByType('resource').filter(r => /^https?:/.test(r.name)).length,
            };
        }""")
        info["overflow"] = info["scrollW"] > info["innerW"] + 1
        result["pages"][str(w)] = info
        if w == 390:
            page.screenshot(path=str(out_dir / "verify-export-390.png"), full_page=True)
    # HTML + 素材文件夹
    if folder_index is not None:
        page.set_viewport_size({"width": 390, "height": 844})
        page.goto(folder_index.as_uri(), wait_until="load")
        page.wait_for_timeout(500)
        finfo = page.evaluate("""() => ({imgs: document.images.length, loaded: Array.from(document.images).filter(i => i.complete && i.naturalWidth > 0).length, overflow: document.documentElement.scrollWidth > window.innerWidth + 1})""")
        result["folder"] = finfo
    result["errors"] = errors
    browser.close()

print(json.dumps(result, ensure_ascii=False, indent=1))
