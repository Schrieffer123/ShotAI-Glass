/* =========================================================
   ShotAI · 截图答题 — Liquid Glass prototype interactions
   ========================================================= */
(function () {
  'use strict';

  var $ = function (sel, scope) { return (scope || document).querySelector(sel); };
  var $$ = function (sel, scope) { return Array.prototype.slice.call((scope || document).querySelectorAll(sel)); };
  var root = document.documentElement;
  var screen = $('#screen');
  var ball = $('#ball');
  var menu = $('#menu');
  var answer = $('#answer');
  var coachEl = $('#coach');
  var demoOff = $('#demoOff');

  var state = {
    view: 'home',
    running: true,
    menuOpen: false,
    answerOpen: false,
    demoStarted: false,
    lastKind: 'shot',
    answerText: '3. A',
    timers: []
  };

  var closeTimer = null;
  var menuTimer = null;
  var toastTimer = null;

  var DEFAULT_PROMPT =
    '这是一道或多道题目的截图（可能是切成几段的长截图）。\n' +
    '只输出答案本身，绝对不要写推理过程、不要复述题目、不要解释为什么：\n' +
    '1. 单项选择题：一行，格式「题号. 字母」，例如 3. A\n' +
    '2. 多项选择题：一行，格式「题号. 字母、字母」，例如 4. A、B、D\n' +
    '3. 判断题：一行，格式「题号. 正确」或「题号. 错误」\n' +
    '4. 填空题：一行，格式「题号. 要填的内容」，多个空用 / 分隔\n' +
    '5. 计算或简答：最多两行，第一行最终结果，第二行不超过 20 字的关键过程\n' +
    '有几道题就输出几行（看题号，一道不漏、不合并）；看不清的写「第N题：看不清」。\n' +
    '除了这些答案行，不要输出任何其它文字。';

  var SHOT = {
    lines: ['3. A'],
    tags: ['1 题', '2.4s', '186 KB', '¥0.0021'],
    meta: '识别完成 · 1 题 · 2.4s',
    think: '定位题干关键词「拓扑结构」→ 星型拓扑中心节点是单点故障 → 其余选项与教材定义冲突。只输出答案行。'
  };

  var LONG = {
    lines: ['3. A', '4. B、C'],
    tags: ['2 题', '4.6s', '412 KB', '¥0.0042'],
    meta: '长图 3 段已合并 · 2 题',
    think: '长截图按顺序切成 3 段，合并后识别出第 3、4 题；按「题号. 字母」逐行输出，不合并题号。'
  };

  /* ---------------- helpers ---------------- */

  function clamp(v, min, max) { return Math.min(max, Math.max(min, v)); }

  function toast(msg) {
    var el = $('#toast');
    el.textContent = msg;
    el.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { el.classList.remove('show'); }, 1900);
  }

  function copyText(text) {
    var done = function () { toast('已复制到剪贴板'); };
    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(text).then(done).catch(function () { fallbackCopy(text, done); });
    } else {
      fallbackCopy(text, done);
    }
  }

  function fallbackCopy(text, done) {
    var ta = document.createElement('textarea');
    ta.value = text;
    ta.setAttribute('readonly', '');
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.select();
    try { document.execCommand('copy'); done(); } catch (err) { toast('复制失败，请长按选择'); }
    document.body.removeChild(ta);
  }

  function clearTimers() {
    state.timers.forEach(clearTimeout);
    state.timers = [];
  }

  function scaleFactor() {
    var w = screen.getBoundingClientRect().width;
    var base = screen.clientWidth || 390;
    return w > 0 && base > 0 ? w / base : 1;
  }

  function screenW() { return screen.clientWidth || 390; }
  function screenH() { return screen.clientHeight || 844; }

  function cssVar(name) {
    var v = parseFloat(getComputedStyle(root).getPropertyValue(name));
    return isNaN(v) ? 0 : v;
  }

  function safeTop() { return cssVar('--safe-top'); }
  function safeBottom() { return cssVar('--safe-bottom'); }

  // 横屏矮窗口：底部标签栏变成左侧导航轨，球的可用区域跟着变
  var railQuery = window.matchMedia('(orientation: landscape) and (max-height: 560px)');
  function isRail() { return railQuery.matches; }

  /* ---------------- persistence ----------------
     原生壳把值写进 SharedPreferences，浏览器里退化成 localStorage，
     所以「开着悬浮球」这件事在进程被杀掉之后依然有效。 */

  var PREFIX = 'shotai.v4.';
  var native = (window.ShotAI && window.ShotAI.getPref) ? window.ShotAI : null;
  var isNative = !!(native && native.nativeShell && native.nativeShell() === '1');
  var nativeState = { overlay: false, images: false, notif: false, running: false, projection: false };

  function storeGet(key, fallback) {
    var raw = null;
    try { if (native) { raw = native.getPref(PREFIX + key); } } catch (e) { raw = null; }
    if (raw === null || raw === undefined || raw === '') {
      try { raw = localStorage.getItem(PREFIX + key); } catch (e) { raw = null; }
    }
    if (raw === null || raw === undefined || raw === '') { return fallback; }
    try { return JSON.parse(raw); } catch (e) { return fallback; }
  }

  function storeSet(key, value) {
    var raw;
    try { raw = JSON.stringify(value); } catch (e) { return; }
    try { if (native) { native.setPref(PREFIX + key, raw); } } catch (e) { /* ignore */ }
    try { localStorage.setItem(PREFIX + key, raw); } catch (e) { /* ignore */ }
  }

  /* ---------------- ball placement ---------------- */

  function ballBounds() {
    var bw = ball.offsetWidth || 52;
    var bh = ball.offsetHeight || bw;
    var rail = isRail();
    return {
      minX: (rail ? 84 + cssVar('--safe-left') : 8 + cssVar('--safe-left')),
      maxX: screenW() - bw - 8 - cssVar('--safe-right'),
      minY: Math.max(rail ? 44 : 54, safeTop() + 8),
      maxY: rail ? screenH() - bh - 14 - safeBottom() : screenH() - bh - 88
    };
  }

  function clampBall(x, y) {
    var b = ballBounds();
    return { x: clamp(x, b.minX, b.maxX), y: clamp(y, b.minY, b.maxY) };
  }

  function saveBallPos() {
    var bw = ball.offsetWidth || 52;
    var bh = ball.offsetHeight || bw;
    storeSet('ball.rx', +(((ball.offsetLeft + bw / 2) / screenW()).toFixed(4)));
    storeSet('ball.ry', +(((ball.offsetTop + bh / 2) / screenH()).toFixed(4)));
  }

  function placeBall(x, y, save) {
    var p = clampBall(x, y);
    ball.style.left = p.x + 'px';
    ball.style.top = p.y + 'px';
    if (save) { saveBallPos(); }
    positionCoach();
  }

  function restoreBallPos() {
    var bw = ball.offsetWidth || 52;
    var rx = storeGet('ball.rx', null);
    var ry = storeGet('ball.ry', null);
    var bh = ball.offsetHeight || bw;
    if (typeof rx === 'number' && typeof ry === 'number' && isFinite(rx) && isFinite(ry)) {
      placeBall(rx * screenW() - bw / 2, ry * screenH() - bh / 2, false);
    } else {
      // 首次启动：贴右下角，横竖屏都不会压住主按钮
      var bd = ballBounds();
      placeBall(bd.maxX, bd.maxY, false);
    }
  }

  function positionCoach() {
    if (!coachEl || coachEl.hidden) { return; }
    var bw = ball.offsetWidth || 52;
    var bh = ball.offsetHeight || bw;
    var cw = coachEl.offsetWidth || 96;
    var ch = coachEl.offsetHeight || 26;
    var cx = ball.offsetLeft + bw / 2;
    var cy = ball.offsetTop + bh / 2;
    var W = screenW();
    var side = cx > W * 0.58 ? 'left' : (cx < W * 0.42 ? 'right' : '');
    var left;
    var top;

    if (side === 'left' && cx - cw - 14 > 6) {
      left = ball.offsetLeft - cw - 12;
      top = clamp(cy - ch / 2, Math.max(8, safeTop() + 4), screenH() - ch - 12);
    } else if (side === 'right' && cx + cw + 14 < W - 6) {
      left = ball.offsetLeft + bw + 12;
      top = clamp(cy - ch / 2, Math.max(8, safeTop() + 4), screenH() - ch - 12);
    } else {
      side = '';
      left = clamp(cx - cw / 2, 10, W - cw - 10);
      top = ball.offsetTop - ch - 12;
      var below = top < Math.max(6, safeTop() + 4);
      coachEl.classList.toggle('is-below', below);
      if (below) { top = ball.offsetTop + bh + 12; }
    }

    coachEl.classList.toggle('is-side', side === 'left');
    coachEl.classList.toggle('is-flip', side === 'right');
    coachEl.style.left = left + 'px';
    coachEl.style.right = 'auto';
    coachEl.style.top = top + 'px';
    coachEl.style.bottom = 'auto';
    coachEl.style.setProperty('--arrow-x', clamp(cx - left, 14, cw - 14) + 'px');
    coachEl.style.setProperty('--arrow-y', clamp(cy - top, 10, ch - 10) + 'px');
  }

  function showCoach() {
    if (!coachEl || state.demoStarted) { return; }
    coachEl.hidden = false;
    positionCoach();
  }

  function updateDemoOff() {
    if (!demoOff) { return; }
    demoOff.hidden = !(state.view === 'overlay' && !state.running);
  }

  /* ---------------- device fit ---------------- */

  function fitDevice() {
    // 原生壳里画布本来就是整块屏幕，不需要缩放。
    // 一旦写入内联 scale，WebView 在生成玻璃模糊的「背景副本」时还会用这个旧比例，
    // 结果整页被缩小着再画一层（重影）。所以原生模式直接跳过。
    if (isNative) { return; }
    var vw = window.innerWidth;
    var vh = window.innerHeight;
    var narrow = vw <= 980;
    var availW = Math.min(520, vw - (narrow ? 28 : 80));
    var availH = Math.max(430, vh - (narrow ? 180 : 152));
    var s = Math.min(1, availW / 410, availH / 864);
    s = Math.max(0.42, s);
    var wrap = $('#deviceWrap');
    $('#device').style.transform = 'scale(' + s + ')';
    wrap.style.width = Math.round(410 * s) + 'px';
    wrap.style.height = Math.round(864 * s) + 'px';
  }

  /* ---------------- views ---------------- */

  function setView(v) {
    state.view = v;

    $$('.view').forEach(function (el) {
      var on = el.getAttribute('data-view') === v;
      el.classList.toggle('is-active', on);
      el.setAttribute('aria-hidden', on ? 'false' : 'true');
      if ('inert' in el) { el.inert = !on; }
    });

    $$('.screen-nav button').forEach(function (b) {
      var on = b.getAttribute('data-goto') === v;
      b.classList.toggle('is-active', on);
      if (on) { b.setAttribute('aria-current', 'page'); } else { b.removeAttribute('aria-current'); }
    });

    $$('.tab').forEach(function (t) {
      t.classList.toggle('is-active', t.getAttribute('data-tab') === v);
    });

    screen.classList.toggle('on-light', v === 'overlay');
    $('#tabbar').hidden = v === 'overlay';

    // 浅色页面要把系统栏图标切成深色，否则白图标看不到
    try {
      if (window.ShotAI && window.ShotAI.setLightBars) { window.ShotAI.setLightBars(v === 'overlay'); }
    } catch (e) { /* browser */ }

    var view = document.querySelector('.view[data-view="' + v + '"]');
    if (view) { view.scrollTop = 0; }
    screen.classList.remove('is-scrolled');

    closeMenu();
    closeAnswer(true);
    updateDemoOff();
    if (v === 'overlay') { positionCoach(); }
  }

  /* ---------------- power ---------------- */

  function setRunning(on, silent) {
    state.running = !!on;
    storeSet('running', state.running);
    screen.classList.toggle('is-paused', !state.running);

    var pill = $('[data-bind="pill"]');
    if (pill) { pill.classList.toggle('pill--off', !on); }
    $$('[data-bind="status"]').forEach(function (el) { el.textContent = on ? '运行中' : '已停止'; });

    var title = $('[data-bind="heroTitle"]');
    var sub = $('[data-bind="heroSub"]');
    var label = $('[data-bind="powerLabel"]');
    var icon = $('#powerIcon');

    if (title) { title.textContent = on ? '悬浮球已就绪' : '悬浮球已停止'; }
    if (sub) { sub.textContent = on ? '点悬浮球 → 截屏，答案自动弹出' : '开启后，悬浮球会浮在其他应用上层'; }
    if (label) { label.textContent = on ? '停止悬浮球' : '开启悬浮球'; }
    if (icon) { icon.setAttribute('href', on ? '#i-power' : '#i-play'); }

    ball.classList.toggle('is-hidden', !state.running);
    if (!state.running) {
      closeMenu();
      closeAnswer();
      if (coachEl) { coachEl.hidden = true; }
    } else {
      restoreBallPos();
      showCoach();
    }

    updateDemoOff();
    if (!silent) { toast(state.running ? '悬浮球已启动' : '悬浮球已停止'); }
  }

  /* ---------------- native bridge ---------------- */

  var PERM_NAME = { overlay: '悬浮窗', images: '读取截图', projection: '录屏', notif: '通知' };

  function paintPerms() {
    $$('[data-perm]').forEach(function (el) {
      var key = el.getAttribute('data-perm');
      var ok = !!nativeState[key];
      el.classList.toggle('warn', !ok);
      var use = el.querySelector('svg.i use');
      if (use) { use.setAttribute('href', ok ? '#i-check' : '#i-warn'); }
      var state = el.querySelector('.rstate');
      if (state) {
        state.classList.toggle('warn', !ok);
        state.innerHTML = '<svg class="i" aria-hidden="true"><use href="#i-' + (ok ? 'check' : 'warn') + '"/></svg>' + (ok ? '已授予' : '去授权');
      }
    });
    if (!isNative) { return; }
    var pill = $('[data-bind="pill"]');
    if (pill) { pill.classList.toggle('pill--off', !nativeState.running); }
  }

  function requestPerm(key) {
    if (nativeState[key]) { toast(PERM_NAME[key] + '已授予'); return; }
    if (key === 'projection') { native.startBall(); return; }
    if (key === 'overlay') { native.requestOverlay(); }
    else if (key === 'images') { native.requestImages(); }
    else if (key === 'notif') { native.requestNotif(); }
  }

  function toggleBall() {
    if (!isNative) { setRunning(!state.running); return; }
    if (nativeState.running) { native.stopBall(); return; }
    if (!nativeState.overlay) {
      toast('先允许「显示在其他应用上层」，回来再点一次');
      native.requestOverlay();
      return;
    }
    native.startBall();
    toast('系统会问是否共享屏幕：选「整个屏幕」再允许');
  }

  function collectConfig() {
    var base = $('#baseUrl'), key = $('#apiKey'), model = $('#modelInput'), prompt = $('#promptEditor');
    return JSON.stringify({
      baseUrl: base ? base.value : '',
      apiKey: key ? key.value : '',
      model: model ? model.value : '',
      prompt: prompt ? prompt.value : ''
    });
  }

  function loadConfig() {
    if (!isNative) { return; }
    try {
      var c = JSON.parse(native.getConfig() || '{}');
      if (c.baseUrl) { $('#baseUrl').value = c.baseUrl; }
      if (typeof c.apiKey === 'string') { $('#apiKey').value = c.apiKey; }
      if (c.model) { $('#modelInput').value = c.model; }
      if (c.prompt) {
        $('#promptEditor').value = c.prompt;
        var pv = $('#promptPreview');
        if (pv) { pv.textContent = c.prompt; }
      }

    } catch (e) { /* keep defaults */ }
  }

  window.__nativeState = function (st) {
    if (st) { nativeState = st; }
    paintPerms();
    if (isNative) { setRunning(!!nativeState.running, true); }
  };

  window.__connResult = function (ok, msg) {
    var btn = $('#testBtn');
    if (btn) { btn.disabled = false; }
    var title = $('#connTitle'), sub = $('#connSub'), icon = $('#connIcon use');
    if (title) { title.textContent = ok ? '连接正常' : '连接失败'; }
    if (sub) { sub.textContent = msg || ''; }
    if (icon) { icon.setAttribute('href', ok ? '#i-check' : '#i-warn'); }
    toast((ok ? '连通正常：' : '连接失败：') + (msg || ''));
  };

  /* ---------------- menu ---------------- */

  function positionMenu() {
    var mw = menu.offsetWidth || 208;
    var mh = menu.offsetHeight || 198;
    var bw = ball.offsetWidth;
    var bh = ball.offsetHeight;

    var left = clamp(ball.offsetLeft + bw - mw, 10, screenW() - mw - 10);
    var top = ball.offsetTop - mh - 10;
    if (top < 54) { top = ball.offsetTop + bh + 10; }

    menu.style.left = left + 'px';
    menu.style.top = top + 'px';
    menu.style.transformOrigin = (ball.offsetLeft + bw / 2 < screenW() / 2) ? 'bottom left' : 'bottom right';
  }

  function openMenu() {
    if (!state.running) { toast('先开启悬浮球'); return; }
    clearTimeout(menuTimer);
    menu.hidden = false;
    positionMenu();
    requestAnimationFrame(function () { menu.classList.add('is-open'); });
    state.menuOpen = true;
    ball.classList.add('is-active');
    ball.setAttribute('aria-expanded', 'true');
    if (coachEl) { coachEl.hidden = true; }
  }

  function closeMenu() {
    clearTimeout(menuTimer);
    menu.classList.remove('is-open');
    menuTimer = setTimeout(function () {
      if (!state.menuOpen) { menu.hidden = true; }
    }, 460);
    state.menuOpen = false;
    ball.classList.remove('is-active');
    ball.setAttribute('aria-expanded', 'false');
  }

  function toggleMenu() {
    if (state.menuOpen) { closeMenu(); } else { openMenu(); }
  }

  /* ---------------- answer ---------------- */

  var ballHome = null;

  // 面板高度会从「识别中」变成「有结果」，所以这个函数要能重复调用
  function reserveBall() {
    if (!state.running) { return; }
    var bw = ball.offsetWidth;
    var bh = ball.offsetHeight;
    var ax = answer.offsetLeft;
    var ay = answer.offsetTop;
    var aw = answer.offsetWidth;
    var ah = answer.offsetHeight;
    if (!aw || !ah) { return; }

    if (!ballHome) {
      var hit = ball.offsetLeft + bw > ax && ball.offsetLeft < ax + aw
        && ball.offsetTop + bh > ay && ball.offsetTop < ay + ah;
      if (!hit) { return; }
      ballHome = { x: ball.offsetLeft, y: ball.offsetTop };
    }

    var drawer = aw < screenW() * 0.6 && ah > screenH() * 0.5;
    if (drawer) {
      placeBall(ax - bw - 12, ballHome.y, false);
    } else {
      placeBall(ballHome.x, ay - bh - 12, false);
    }
  }

  function releaseBall() {
    if (!ballHome) { return; }
    placeBall(ballHome.x, ballHome.y, false);
    ballHome = null;
  }

  function openAnswerShell() {
    clearTimeout(closeTimer);
    answer.hidden = false;
    state.answerOpen = true;
    requestAnimationFrame(function () {
      answer.classList.add('is-open');
      reserveBall();
    });
  }

  function closeAnswer(silent) {
    clearTimers();
    clearTimeout(closeTimer);
    answer.classList.remove('is-open');
    state.answerOpen = false;
    releaseBall();
    ball.classList.remove('is-loading');
    closeTimer = setTimeout(function () {
      if (!state.answerOpen) { answer.hidden = true; }
    }, 600);
    if (!silent) { /* nothing else */ }
  }

  function renderAnswer(data) {
    $('#ansLines').innerHTML = data.lines.map(function (l) {
      return '<div>' + l + '</div>';
    }).join('');
    $('#ansTags').innerHTML = data.tags.map(function (t, i) {
      var last = i === data.tags.length - 1;
      return '<span class="' + (last ? 'hl' : '') + '">' + t + '</span>';
    }).join('');
    $('#ansMeta').textContent = data.meta;
    var think = $('.think p');
    if (think) { think.textContent = data.think; }
    $('#ansLoading').hidden = true;
    $('#ansResult').hidden = false;
    $('#loadBar').style.width = '100%';
    ball.classList.remove('is-loading');
    state.answerText = data.lines.join('\n');
    requestAnimationFrame(reserveBall);
  }

  function startDemo(kind) {
    if (!state.running) { toast('先开启悬浮球'); return; }
    kind = kind || 'shot';
    clearTimers();
    clearTimeout(closeTimer);
    state.demoStarted = true;
    storeSet('demoStarted', true);
    state.lastKind = kind;
    if (coachEl) { coachEl.hidden = true; }
    closeMenu();

    answer.hidden = false;
    state.answerOpen = true;
    $('#ansLoading').hidden = false;
    $('#ansResult').hidden = true;
    $('#ansMeta').textContent = '正在识别';
    $('#loadText').textContent = kind === 'long' ? '等长截屏…' : '正在抓屏…';
    $('#loadBar').style.width = '10%';
    ball.classList.add('is-loading');
    requestAnimationFrame(function () {
      answer.classList.add('is-open');
      reserveBall();
    });

    state.timers.push(setTimeout(function () {
      $('#loadText').textContent = kind === 'long' ? '正在看题（长图 3 段）…' : '已拿到截图，正在看题…';
      $('#loadBar').style.width = '54%';
    }, 900));

    state.timers.push(setTimeout(function () {
      $('#loadText').textContent = '正在识别…';
      $('#loadBar').style.width = '88%';
    }, 1650));

    state.timers.push(setTimeout(function () {
      renderAnswer(kind === 'long' ? LONG : SHOT);
    }, 2350));
  }

  function showLast() {
    state.demoStarted = true;
    state.lastKind = state.lastKind || 'shot';
    clearTimers();
    openAnswerShell();
    renderAnswer(state.lastKind === 'long' ? LONG : SHOT);
  }

  /* ---------------- ball drag ---------------- */

  var drag = null;

  ball.addEventListener('pointerdown', function (e) {
    if (e.button !== 0 && e.button !== undefined) { return; }
    if (!state.running) { return; }
    try { ball.setPointerCapture(e.pointerId); } catch (err) { /* ignore */ }
    ballHome = null;
    drag = {
      sx: e.clientX,
      sy: e.clientY,
      ox: ball.offsetLeft,
      oy: ball.offsetTop,
      moved: false
    };
    ball.style.transition = 'none';
  });

  ball.addEventListener('pointermove', function (e) {
    if (!drag) { return; }
    var sf = scaleFactor();
    var dx = (e.clientX - drag.sx) / sf;
    var dy = (e.clientY - drag.sy) / sf;
    if (Math.sqrt(dx * dx + dy * dy) > 6) { drag.moved = true; }
    var bd = ballBounds();
    ball.style.left = clamp(drag.ox + dx, bd.minX, bd.maxX) + 'px';
    ball.style.top = clamp(drag.oy + dy, bd.minY, bd.maxY) + 'px';
    if (state.menuOpen) { positionMenu(); }
  });

  ball.addEventListener('pointerup', function () {
    if (!drag) { return; }
    var moved = drag.moved;
    drag = null;
    ball.style.transition = '';
    if (!moved) {
      toggleMenu();
      return;
    }
    var bw = ball.offsetWidth;
    var x = ball.offsetLeft;
    var bd = ballBounds();
    var target = (x + bw / 2 < screenW() / 2) ? bd.minX : bd.maxX;
    ball.style.transition = 'left .46s cubic-bezier(.34,1.22,.5,1)';
    ball.style.left = target + 'px';
    setTimeout(function () { ball.style.transition = ''; }, 480);
    if (state.menuOpen) { closeMenu(); }
    saveBallPos();
    positionCoach();
    toast('已贴边，下次还在这个位置');
  });

  ball.addEventListener('pointercancel', function () {
    drag = null;
    ball.style.transition = '';
  });

  ball.addEventListener('click', function (e) {
    if (e.detail === 0) { toggleMenu(); }
  });

  /* ---------------- direct bindings ---------------- */

  var orb = $('#orb');
  if (orb) { orb.addEventListener('click', toggleBall); }

  var powerBtn = $('#powerBtn');
  if (powerBtn) { powerBtn.addEventListener('click', toggleBall); }

  $$('[data-quick]').forEach(function (btn) {
    btn.addEventListener('click', function () {
      if (!state.running) { toast('先开启悬浮球'); return; }
      var kind = btn.getAttribute('data-quick');
      if (isNative) {
        if (kind === 'shot') { native.shoot(); toast('抓屏中…'); return; }
        if (kind === 'long') { native.longShot(); return; }
        toast('答案在悬浮窗里，收起应用也能看');
        return;
      }
      setView('overlay');
      if (kind === 'last') {
        showLast();
      } else {
        setTimeout(function () {
          if (state.view === 'overlay') { startDemo(kind); }
        }, 380);
      }
    });
  });

  $$('[data-act]').forEach(function (btn) {
    btn.addEventListener('click', function () {
      var act = btn.getAttribute('data-act');
      if (act === 'settings') {
        closeMenu();
        setView('settings');
        return;
      }
      if (act === 'last') {
        closeMenu();
        setView('overlay');
        setTimeout(showLast, 120);
        return;
      }
      setView('overlay');
      setTimeout(function () { startDemo(act); }, 120);
    });
  });

  $$('[data-close-answer]').forEach(function (btn) {
    btn.addEventListener('click', function () { closeAnswer(); });
  });

  $$('[data-copy-answer]').forEach(function (btn) {
    btn.addEventListener('click', function () { copyText(state.answerText || '3. A'); });
  });

  // 记录是动态渲染的，复制按钮改用事件委托
  document.addEventListener('click', function (e) {
    var btn = e.target && e.target.closest ? e.target.closest('[data-copy]') : null;
    if (btn) { copyText(btn.getAttribute('data-copy')); }
  });

  /* ---------------- real history ----------------
     页面里原先那 128 条是设计稿的静态示例，新装也会出现，属于假数据。
     原生模式下把它们全部隐藏，改用 ShotAI.history() 返回的真实记录。 */

  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function hhmm(t) {
    var d = new Date(t);
    return ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2);
  }

  function dayLabel(t) {
    var now = new Date();
    var d = new Date(t);
    var today = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
    var that = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
    var diff = Math.round((today - that) / 86400000);
    if (diff <= 0) { return '今天'; }
    if (diff === 1) { return '昨天'; }
    return (d.getMonth() + 1) + ' 月 ' + d.getDate() + ' 日';
  }

  function renderHistory() {
    if (!isNative) { return; }
    var view = document.querySelector('.view[data-view="history"]');
    if (!view) { return; }

    var rows = [];
    try { rows = JSON.parse(native.history() || '[]'); } catch (e) { rows = []; }
    if (!rows || typeof rows.length !== 'number') { rows = []; }

    // 先清掉上一次渲染的真实节点
    Array.prototype.slice.call(view.querySelectorAll('.is-live')).forEach(function (n) {
      n.parentNode.removeChild(n);
    });

    // 设计稿里的示例节点直接从 DOM 移除，避免被搜索/筛选统计到
    Array.prototype.slice.call(view.querySelectorAll(
      'details.record:not(.is-live), .group-label:not(.is-live)'
    )).forEach(function (n) {
      n.parentNode.removeChild(n);
    });

    var countEl = $('#recordCount');
    if (countEl) { countEl.textContent = String(rows.length); }

    // 统计：今日题数 + 平均用时（花费没法算，就不摆一个假数字）
    var stats = view.querySelector('.stats');
    if (stats) {
      if (rows.length) {
        var todayCount = 0;
        var sum = 0;
        rows.forEach(function (r) {
          if (dayLabel(Number(r.t) || 0) === '今天') { todayCount++; }
          sum += Number(r.ms) || 0;
        });
        var avg = (sum / rows.length) / 1000;
        stats.innerHTML =
          '<div class="stat glass"><b>' + todayCount + '</b><span>今日</span></div>' +
          '<div class="stat glass"><b>' + avg.toFixed(1) + 's</b><span>用时</span></div>';
        stats.style.gridTemplateColumns = 'repeat(2, minmax(0, 1fr))';
        stats.style.display = '';
        // CSS 里为了防「假数据闪一下」把它设成了 hidden，这里要恢复
        stats.style.visibility = 'visible';
      } else {
        stats.style.display = 'none';
      }
    }

    var oldEmpty = $('#emptyRecords');
    if (oldEmpty) { oldEmpty.parentNode.removeChild(oldEmpty); }

    // 首页「最近」同样是静态示例，换成真实的最新两条；没有就整段收起
    var home = document.querySelector('.view[data-view="home"]');
    if (home) {
      home.classList.toggle('is-loose', !rows.length);
      var head = home.querySelector('.section-head');
      var list = home.querySelector('.list');
      if (head && list) {
        if (rows.length) {
          head.style.display = 'flex';
          list.style.display = 'block';
          list.innerHTML = '';
          rows.slice(0, 2).forEach(function (r) {
            var t = Number(r.t) || 0;
            var full = String(r.a || '');
            var secs = (Number(r.ms) || 0) / 1000;
            var b = document.createElement('button');
            b.type = 'button';
            b.className = 'rec-row';
            b.setAttribute('data-goto', 'history');
            b.innerHTML =
              '<span class="thumb">题</span>' +
              '<span class="rec-main"><b>' + esc(full.split('\n')[0].slice(0, 26)) + '</b>' +
              '<span>' + esc(r.k || '截屏') + ' · ' + secs.toFixed(1) + 's</span></span>' +
              '<span class="rec-time">' + hhmm(t) + '</span>';
            list.appendChild(b);
          });
        } else {
          head.style.display = 'none';
          list.style.display = 'none';
        }
      }
    }

    if (!rows.length) {
      var empty = document.createElement('p');
      empty.id = 'emptyRecords';
      empty.className = 'empty-state';
      empty.textContent = '还没有记录';
      var anchor0 = view.querySelector('.search');
      if (anchor0 && anchor0.parentNode) {
        anchor0.parentNode.insertBefore(empty, anchor0.nextSibling);
      } else {
        view.appendChild(empty);
      }
      return;
    }

    var frag = document.createDocumentFragment();
    var lastLabel = '';
    rows.forEach(function (r) {
      var t = Number(r.t) || Date.now();
      var label = dayLabel(t);
      if (label !== lastLabel) {
        var g = document.createElement('div');
        g.className = 'group-label is-live';
        var n = 0;
        rows.forEach(function (x) { if (dayLabel(Number(x.t) || 0) === label) { n++; } });
        g.innerHTML = '<b>' + esc(label) + '</b><span>' + n + ' 条</span>';
        frag.appendChild(g);
        lastLabel = label;
      }

      var full = String(r.a || '');
      var head = full.split('\n')[0].slice(0, 30);
      var secs = (Number(r.ms) || 0) / 1000;

      var d = document.createElement('details');
      d.className = 'record is-live';
      d.innerHTML =
        '<summary><span class="thumb">题</span>' +
        '<span class="r-body"><b>' + esc(head) + '</b>' +
        '<span>' + esc(r.k || '截屏') + ' · ' + secs.toFixed(1) + 's</span></span>' +
        '<span class="r-time">' + hhmm(t) + '</span>' +
        '<svg class="i chev" aria-hidden="true"><use href="#i-chevron-right"/></svg></summary>' +
        '<div class="rec-more"><p>' + esc(full) + '</p>' +
        '<div class="mini-actions">' +
        '<button type="button" class="mini-btn" data-copy="' + esc(full) + '">' +
        '<svg class="i" aria-hidden="true"><use href="#i-copy"/></svg>复制</button>' +
        '</div></div>';
      frag.appendChild(d);
    });

    var anchor = view.querySelector('.search');
    if (anchor && anchor.parentNode) {
      anchor.parentNode.insertBefore(frag, anchor.nextSibling);
    } else {
      view.appendChild(frag);
    }
  }

  /* ---------------- delegated ---------------- */

  document.addEventListener('click', function (e) {
    var goto = e.target.closest('[data-goto]');
    if (goto) {
      setView(goto.getAttribute('data-goto'));
      return;
    }
    var tab = e.target.closest('[data-tab]');
    if (tab) {
      setView(tab.getAttribute('data-tab'));
      return;
    }
    var t = e.target.closest('[data-toast]');
    if (t) { toast(t.getAttribute('data-toast')); return; }
    var perm = e.target.closest('[data-perm]');
    if (perm) {
      var pkey = perm.getAttribute('data-perm');
      if (!isNative) { toast(PERM_NAME[pkey] + '：演示模式不申请真实权限'); return; }
      requestPerm(pkey);
      return;
    }
  });

  var quizBack = $('#quizBack');
  if (quizBack) {
    quizBack.addEventListener('click', function () { setView('home'); });
  }

  var demoStart = $('#demoStart');
  if (demoStart) {
    demoStart.addEventListener('click', function () { setRunning(true); });
  }

  /* ---------------- connection ---------------- */

  var revealKey = $('#revealKey');
  if (revealKey) {
    revealKey.addEventListener('click', function () {
      var input = $('#apiKey');
      var show = input.type === 'password';
      input.type = show ? 'text' : 'password';
      $('#eyeIcon').setAttribute('href', show ? '#i-eye-off' : '#i-eye');
      revealKey.setAttribute('aria-label', show ? '隐藏 API Key' : '显示 API Key');
    });
  }

  $$('[data-model]').forEach(function (btn) {
    btn.addEventListener('click', function () {
      $$('[data-model]').forEach(function (b) { b.classList.toggle('on', b === btn); });
      $('#modelInput').value = btn.getAttribute('data-model');
    });
  });

  var testBtn = $('#testBtn');
  if (testBtn) {
    testBtn.addEventListener('click', function () {
      if (testBtn.disabled) { return; }
      if (isNative) {
        testBtn.disabled = true;
        $('#connTitle').textContent = '正在自测…';
        $('#connSub').textContent = '请求 /models，检查 Key 与网络';
        if (!native.setConfig(collectConfig())) {
          window.__connResult(false, '无法安全保存配置');
          return;
        }
        native.testConnection();
        return;
      }
      testBtn.disabled = true;
      $('#connTitle').textContent = '正在自测…';
      $('#connSub').textContent = '演示模式：不会真的发请求';
      setTimeout(function () {
        $('#connTitle').textContent = '连接正常';
        $('#connSub').textContent = 'api.deepseek.com · 238 ms · HTTP 200';
        testBtn.disabled = false;
        toast('连通正常：HTTP 200 · 238 ms');
      }, 1250);
    });
  }

  var saveConfig = $('#saveConfig');
  if (saveConfig) {
    saveConfig.addEventListener('click', function () {
      if (isNative && !native.setConfig(collectConfig())) { toast('无法安全保存配置'); return; }
      toast('配置已保存到本机');
    });
  }

  var editor = $('#promptEditor');
  var preview = $('#promptPreview');
  var editBtn = $('#editPrompt');

  function syncPreview() {
    if (preview && editor) { preview.textContent = editor.value; }
  }

  if (editor) { editor.value = DEFAULT_PROMPT; syncPreview(); }

  function openEditor() {
    if (!editor) { return; }
    editor.hidden = false;
    if (preview) { preview.hidden = true; }
    var foot = $('#promptFoot');
    if (foot) { foot.hidden = false; }
    if (editBtn) { editBtn.textContent = '收起'; }
    try { editor.focus(); } catch (e) { /* ignore */ }
  }

  function closeEditor() {
    if (!editor) { return; }
    editor.hidden = true;
    if (preview) { preview.hidden = false; }
    var foot = $('#promptFoot');
    if (foot) { foot.hidden = true; }
    if (editBtn) { editBtn.textContent = '编辑'; }
    syncPreview();
    if (isNative && !native.setConfig(collectConfig())) { toast('无法安全保存配置'); return; }
    toast('提示词已保存');
  }

  function onEditTap() {
    if (!editor.hidden) { closeEditor(); return; }
    var ask = $('#editConfirm');
    if (ask) { ask.hidden = false; return; }
    openEditor();
  }

  if (editBtn) {
    // 整行标头都能点，别只让那个小标签可点
    var editRow = editBtn.closest('.card-title') || editBtn;
    editRow.addEventListener('click', onEditTap);
  }

  var editGo = $('#editGo');
  if (editGo) {
    editGo.addEventListener('click', function () {
      var ask = $('#editConfirm');
      if (ask) { ask.hidden = true; }
      openEditor();
    });
  }

  var editCancel = $('#editCancel');
  if (editCancel) {
    editCancel.addEventListener('click', function () {
      var ask = $('#editConfirm');
      if (ask) { ask.hidden = true; }
    });
  }

  var resetPrompt = $('#resetPrompt');
  if (resetPrompt) {
    resetPrompt.addEventListener('click', function () {
      editor.value = DEFAULT_PROMPT;
      toast('已恢复默认提示词');
    });
  }

  /* ---------------- history ---------------- */

  var search = $('.search input');

  function applyFilter() {
    var q = search ? search.value.trim().toLowerCase() : '';
    var visible = 0;

    $$('details.record').forEach(function (rec) {
      var ok = !q || rec.textContent.toLowerCase().indexOf(q) !== -1;
      rec.hidden = !ok;
      if (ok) { visible++; }
    });

    var empty = $('#filterEmpty');
    if (visible === 0 && !empty) {
      empty = document.createElement('p');
      empty.id = 'filterEmpty';
      empty.className = 'empty-state';
      empty.textContent = '没有匹配的记录';
      var view = document.querySelector('.view[data-view="history"]');
      if (view) { view.appendChild(empty); }
    } else if (visible > 0 && empty) {
      empty.remove();
    }
  }

  if (search) { search.addEventListener('input', applyFilter); }

  /* ---------------- settings ---------------- */

  var alpha = $('#alphaRange');
  function paintAlpha(v, silent) {
    v = clamp(parseInt(v, 10) || 85, 55, 100);
    $('#alphaLabel').textContent = v + '%';
    root.style.setProperty('--ball-alpha', (v / 100).toFixed(2));
    var mini = $('.mini-ball');
    if (mini) { mini.style.setProperty('--preview-alpha', (v / 100).toFixed(2)); }
    if (alpha) {
      alpha.value = String(v);
      alpha.style.setProperty('--p', ((v - 55) / 45 * 100) + '%');
    }
    if (!silent) { storeSet('ball.alpha', v); }
  }
  if (alpha) {
    alpha.addEventListener('input', function () { paintAlpha(alpha.value); });
  }

  var edge = $('#edgeSwitch');
  if (edge) {
    edge.addEventListener('click', function () {
      var on = edge.getAttribute('aria-checked') !== 'true';
      edge.setAttribute('aria-checked', String(on));
      storeSet('ball.edge', on);
      toast(on ? '贴边隐藏已开启' : '贴边隐藏已关闭');
    });
  }

  function setWall(w, silent) {
    root.setAttribute('data-wall', w);
    $$('[data-wall-btn]').forEach(function (b) { b.classList.toggle('on', b.getAttribute('data-wall-btn') === w); });
    $$('.wall-picker [data-w]').forEach(function (b) { b.classList.toggle('on', b.getAttribute('data-w') === w); });
    if (!silent) { storeSet('wall', w); }
  }

  function setGlass(g, silent) {
    root.setAttribute('data-glass', g);
    $$('[data-glass-value]').forEach(function (b) { b.classList.toggle('on', b.getAttribute('data-glass-value') === g); });
    $$('[data-glass-btn]').forEach(function (b) { b.classList.toggle('on', b.getAttribute('data-glass-btn') === g); });
    var labels = { light: '轻 · 14px', std: '标准 · 24px', heavy: '厚 · 34px' };
    var label = $('#glassLabel');
    if (label) { label.textContent = labels[g] || labels.std; }
    if (!silent) { storeSet('glass', g); }
  }

  function setFx(mode, silent) {
    var plain = mode === 'plain';
    root.setAttribute('data-fx', plain ? 'plain' : 'liquid');
    var sw = $('#fxSwitch');
    if (sw) { sw.setAttribute('aria-checked', plain ? 'true' : 'false'); }
    var note = $('#fxNote');
    if (note) {
      note.textContent = plain
        ? '已关闭背景模糊、镜面高光与颗粒 · 低 GPU 占用'
        : '关掉背景模糊、镜面高光与颗粒，GPU 占用约降到 1/3';
    }
    if (!silent) {
      storeSet('fx', plain ? 'plain' : 'liquid');
      toast(plain ? '普通玻璃 · 已省电' : '液态玻璃 · 已恢复');
    }
  }

  var fxSwitch = $('#fxSwitch');
  if (fxSwitch) {
    fxSwitch.addEventListener('click', function () {
      setFx(fxSwitch.getAttribute('aria-checked') === 'true' ? 'liquid' : 'plain');
    });
  }

  $$('[data-wall-btn]').forEach(function (b) {
    b.addEventListener('click', function () { setWall(b.getAttribute('data-wall-btn')); });
  });
  $$('.wall-picker [data-w]').forEach(function (b) {
    b.addEventListener('click', function () { setWall(b.getAttribute('data-w')); });
  });
  $$('[data-glass-value]').forEach(function (b) {
    b.addEventListener('click', function () { setGlass(b.getAttribute('data-glass-value')); });
  });
  $$('[data-glass-btn]').forEach(function (b) {
    b.addEventListener('click', function () { setGlass(b.getAttribute('data-glass-btn')); });
  });

  /* ---------------- 反馈邮箱 ---------------- */

  var devMail = $('#devMail');
  if (devMail) {
    devMail.addEventListener('click', function () {
      if (isNative) { native.openIssues(); }
      else { window.location.href = 'https://github.com/Schrieffer123/ShotAI-Glass/issues'; }
    });
  }

  /* ---------------- clear records ---------------- */

  var confirm = $('#confirm');
  var clearBtn = $('#clearBtn');
  if (clearBtn) {
    clearBtn.addEventListener('click', function () {
      var t = $('#confirmText');
      if (t) {
        var n = $('#recordCount') ? parseInt($('#recordCount').textContent, 10) || 0 : 0;
        t.textContent = n > 0
          ? n + ' 条答案会从本机删除，不可恢复。'
          : '本机还没有记录。';
      }
      confirm.hidden = false;
    });
  }
  var cancelClear = $('#cancelClear');
  if (cancelClear) {
    cancelClear.addEventListener('click', function () { confirm.hidden = true; });
  }
  var doClear = $('#doClear');
  if (doClear) {
    doClear.addEventListener('click', function () {
      confirm.hidden = true;
      if (isNative) {
        try { native.clearHistory(); } catch (e) { /* ignore */ }
        renderHistory();
      } else {
        $('#recordCount').textContent = '0';
        $$('details.record').forEach(function (r) { r.remove(); });
        $$('.group-label').forEach(function (g) { g.hidden = true; });
        var stats = $$('.stat b');
        if (stats[0]) { stats[0].textContent = '0'; }
        if (stats[1]) { stats[1].textContent = '0.0s'; }
        if (stats[2]) { stats[2].textContent = '¥0.000'; }
      }
      toast('已清除本机记录');
    });
  }

  /* ---------------- spec sheet ---------------- */

  var spec = $('#spec');
  var specContent = $('#specContent');

  function openSpec() {
    spec.classList.add('is-open');
    document.body.style.overflow = 'hidden';
  }

  function closeSpec() {
    spec.classList.remove('is-open');
    document.body.style.overflow = '';
  }

  ['#specBtn'].forEach(function (sel) {
    var el = $(sel);
    if (el) { el.addEventListener('click', openSpec); }
  });

  var specClose = $('#specClose');
  if (specClose) { specClose.addEventListener('click', closeSpec); }

  if (spec) {
    spec.addEventListener('click', function (e) {
      if (e.target === spec) { closeSpec(); }
    });
  }

  $$('.spec-nav button').forEach(function (btn) {
    btn.addEventListener('click', function () {
      var sec = document.getElementById(btn.getAttribute('data-sec'));
      if (!sec || !specContent) { return; }
      $$('.spec-nav button').forEach(function (b) { b.classList.toggle('is-active', b === btn); });
      if (!specContent.style.position) { specContent.style.position = 'relative'; }
      specContent.scrollTo({ top: sec.offsetTop - 8, behavior: 'smooth' });
    });
  });

  document.addEventListener('keydown', function (e) {
    if (e.key === 'Escape') {
      if (spec.classList.contains('is-open')) { closeSpec(); return; }
      if (state.menuOpen) { closeMenu(); return; }
      if (state.answerOpen) { closeAnswer(); return; }
      if (confirm && !confirm.hidden) { confirm.hidden = true; }
    }
  });

  /* ---------------- specular highlight ---------------- */

  if (window.matchMedia('(hover: hover) and (pointer: fine)').matches) {
    var raf = null;
    var lastEvt = null;
    document.addEventListener('pointermove', function (e) {
      var glass = e.target.closest ? e.target.closest('.glass') : null;
      if (!glass) { return; }
      lastEvt = { x: e.clientX, y: e.clientY, el: glass };
      if (raf) { return; }
      raf = requestAnimationFrame(function () {
        raf = null;
        if (!lastEvt) { return; }
        var r = lastEvt.el.getBoundingClientRect();
        if (!r.width || !r.height) { return; }
        lastEvt.el.style.setProperty('--mx', (((lastEvt.x - r.left) / r.width) * 100).toFixed(1) + '%');
        lastEvt.el.style.setProperty('--my', (((lastEvt.y - r.top) / r.height) * 100).toFixed(1) + '%');
      });
    }, { passive: true });
  }

  /* ---------------- scroll scrim ---------------- */

  $$('.view').forEach(function (view) {
    view.addEventListener('scroll', function () {
      if (view.getAttribute('data-view') !== state.view) { return; }
      screen.classList.toggle('is-scrolled', view.scrollTop > 6);
    }, { passive: true });
  });

  /* ---------------- init ---------------- */

  var lastW = 0;
  var lastH = 0;

  function reflow() {
    fitDevice();
    var w = screenW();
    var h = screenH();
    if (Math.abs(w - lastW) > 40 || Math.abs(h - lastH) > 40) {
      lastW = w;
      lastH = h;
      restoreBallPos();
    } else {
      placeBall(ball.offsetLeft, ball.offsetTop, false);
    }
    positionCoach();
  }

  window.addEventListener('resize', reflow, { passive: true });
  window.addEventListener('orientationchange', function () {
    setTimeout(reflow, 160);
  }, { passive: true });
  if (railQuery.addEventListener) {
    railQuery.addEventListener('change', function () { setTimeout(reflow, 40); });
  }

  fitDevice();
  lastW = screenW();
  lastH = screenH();

  ball.setAttribute('aria-expanded', 'false');

  // 外观先落地，避免启动时闪一下默认玻璃
  setFx(storeGet('fx', 'liquid'), true);
  setGlass(storeGet('glass', 'std'), true);
  setWall(storeGet('wall', 'aurora'), true);
  paintAlpha(storeGet('ball.alpha', 85), true);
  if (edge) { edge.setAttribute('aria-checked', String(!!storeGet('ball.edge', false))); }
  if (coachEl) { coachEl.hidden = true; }

  // 恢复上次的开关与位置：进程被杀掉也不会丢
  state.demoStarted = !!storeGet('demoStarted', false);
  setRunning(isNative ? false : storeGet('running', true), true);
  paintPerms();
  if (isNative) {
    document.documentElement.classList.add('is-native');
    loadConfig();
    // 记录页换成真实数据，设计稿里的示例一律不显示
    renderHistory();
    // 把页面上现有的球体参数推给原生，避免「界面 55%、实际 85%」这种不一致
    try {
      native.setPref(PREFIX + 'ball.alpha', String(storeGet('ball.alpha', 85)));
      native.setPref(PREFIX + 'ball.edge', String(!!storeGet('ball.edge', false)));
    } catch (e) { /* ignore */ }
  }
  restoreBallPos();

  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'hidden') {
      saveBallPos();
    } else if (isNative) {
      // 在别的应用里答题时记录会变，回到应用要刷新
      renderHistory();
    }
  });

  // keep the inactive screens out of the accessibility tree
  $$('.view').forEach(function (v) {
    var on = v.classList.contains('is-active');
    v.setAttribute('aria-hidden', on ? 'false' : 'true');
    if ('inert' in v) { v.inert = !on; }
  });

  /* ---------------- hardware back ----------------
     原生壳把返回键交给页面：先收浮层，再回控制台，最后才退出。 */

  // 悬浮球的「设置」等入口会带着页面名进来
  window.__openView = function (v) {
    if (v) { setView(v); }
    return 'ok';
  };

  window.__handleBack = function () {
    if (spec && spec.classList.contains('is-open')) { closeSpec(); return 'closed:spec'; }
    if (confirm && !confirm.hidden) { confirm.hidden = true; return 'closed:confirm'; }
    var editAsk = $('#editConfirm');
    if (editAsk && !editAsk.hidden) { editAsk.hidden = true; return 'closed:editconfirm'; }
    if (state.view === 'overlay' && !demoOff.hidden) { setView('home'); return 'closed:demooff'; }
    if (state.menuOpen) { closeMenu(); return 'closed:menu'; }
    if (state.answerOpen) { closeAnswer(); return 'closed:answer'; }
    if (state.view !== 'home') { setView('home'); return 'closed:view'; }
    return 'exit';
  };

  console.log('[ShotAI] liquid glass prototype ready');
})();
