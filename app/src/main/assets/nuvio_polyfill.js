// Clean-room sandboxed JS runtime polyfill for Nuvio JS providers (Project Nox Adendo 12 / R9).
// Runs inside isolated Boa (Desktop) / QuickJS (Android) with ZERO host fs/process/net access.
// All outbound requests route strictly through host SSRF-guarded `__noxHostFetchFull` (preferred)
// or fallback `__noxHostFetchText(url, headersJson)`.
(function (g) {
  'use strict';

  var noop = function () {};
  if (typeof g.console === 'undefined') {
    g.console = { log: noop, info: noop, warn: noop, error: noop, debug: noop };
  }

  g.global = g;
  g.window = g;
  g.self = g;
  if (typeof g.SCRAPER_SETTINGS === 'undefined' || g.SCRAPER_SETTINGS === null) {
    g.SCRAPER_SETTINGS = {};
  }
  if (typeof g.module === 'undefined') {
    g.module = { exports: {} };
  }
  if (typeof g.exports === 'undefined') {
    g.exports = g.module.exports;
  }

  // Annex B String.prototype.substr polyfill (omitted in Boa 0.19 without annex-b; needed by node-forge / legacy scrapers).
  if (typeof String.prototype.substr !== 'function') {
    String.prototype.substr = function (start, length) {
      var s = String(this);
      var len = s.length;
      var i = Number(start);
      if (!Number.isFinite(i)) i = 0;
      else if (i < 0) i = Math.max(len + Math.trunc(i), 0);
      else i = Math.trunc(i);
      if (i >= len) return '';
      if (length === undefined) return s.slice(i);
      var n = Number(length);
      if (!Number.isFinite(n) || n <= 0) return '';
      return s.slice(i, i + Math.trunc(n));
    };
  }

  // Base64 (atob / btoa)
  var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=';
  g.btoa = function (input) {
    var str = String(input == null ? '' : input);
    var out = '';
    for (var i = 0; i < str.length; ) {
      var c1 = str.charCodeAt(i++);
      var c2 = str.charCodeAt(i++);
      var c3 = str.charCodeAt(i++);
      if (c1 > 255 || (c2 === c2 && c2 > 255) || (c3 === c3 && c3 > 255)) {
        throw new Error('btoa: Latin1 out of range');
      }
      var e1 = c1 >> 2;
      var e2 = ((c1 & 3) << 4) | (c2 >> 4);
      var e3 = ((c2 & 15) << 2) | (c3 >> 6);
      var e4 = c3 & 63;
      if (isNaN(c2)) { e3 = e4 = 64; } else if (isNaN(c3)) { e4 = 64; }
      out += B64.charAt(e1) + B64.charAt(e2) + B64.charAt(e3) + B64.charAt(e4);
    }
    return out;
  };
  g.atob = function (input) {
    var str = String(input == null ? '' : input).replace(/[\t\n\f\r =]+/g, '');
    var out = '';
    for (var i = 0; i < str.length; ) {
      var c1 = str.charAt(i++), c2 = str.charAt(i++), c3 = str.charAt(i++), c4 = str.charAt(i++);
      var e1 = c1 ? B64.indexOf(c1) : -1;
      var e2 = c2 ? B64.indexOf(c2) : -1;
      var e3 = c3 ? B64.indexOf(c3) : -1;
      var e4 = c4 ? B64.indexOf(c4) : -1;
      var b1 = (e1 << 2) | (e2 >> 4);
      out += String.fromCharCode(b1);
      if (e3 !== -1 && e3 !== 64) {
        out += String.fromCharCode(((e2 & 15) << 4) | (e3 >> 2));
      }
      if (e4 !== -1 && e4 !== 64) {
        out += String.fromCharCode(((e3 & 3) << 6) | e4);
      }
    }
    return out;
  };

  // URLSearchParams
  function URLSearchParams(init) {
    this._pairs = [];
    if (!init) return;
    if (typeof init === 'string') {
      var s = init.charAt(0) === '?' ? init.slice(1) : init;
      if (!s) return;
      var parts = s.split('&');
      for (var i = 0; i < parts.length; i++) {
        if (!parts[i]) continue;
        var eq = parts[i].indexOf('=');
        if (eq >= 0) {
          this._pairs.push([
            decodeURIComponent(parts[i].slice(0, eq).replace(/\+/g, ' ')),
            decodeURIComponent(parts[i].slice(eq + 1).replace(/\+/g, ' ')),
          ]);
        } else {
          this._pairs.push([decodeURIComponent(parts[i].replace(/\+/g, ' ')), '']);
        }
      }
    } else if (typeof init === 'object') {
      var keys = Object.keys(init);
      for (var j = 0; j < keys.length; j++) {
        this._pairs.push([keys[j], String(init[keys[j]])]);
      }
    }
  }
  URLSearchParams.prototype.append = function (k, v) { this._pairs.push([String(k), String(v)]); };
  URLSearchParams.prototype.set = function (k, v) {
    k = String(k); v = String(v);
    var replaced = false;
    var next = [];
    for (var i = 0; i < this._pairs.length; i++) {
      if (this._pairs[i][0] === k) {
        if (!replaced) { next.push([k, v]); replaced = true; }
      } else {
        next.push(this._pairs[i]);
      }
    }
    if (!replaced) next.push([k, v]);
    this._pairs = next;
  };
  URLSearchParams.prototype.get = function (k) {
    for (var i = 0; i < this._pairs.length; i++) if (this._pairs[i][0] === k) return this._pairs[i][1];
    return null;
  };
  URLSearchParams.prototype.toString = function () {
    return this._pairs.map(function (p) {
      return encodeURIComponent(p[0]) + '=' + encodeURIComponent(p[1]);
    }).join('&');
  };
  g.URLSearchParams = URLSearchParams;

  // URL
  function URLPoly(raw, base) {
    var s = String(raw || '').trim();
    if (base && !/^[a-zA-Z][a-zA-Z0-9+.-]*:\/\//.test(s)) {
      var b = new URLPoly(String(base));
      if (s.indexOf('//') === 0) s = b.protocol + s;
      else if (s.charAt(0) === '/') s = b.origin + s;
      else s = b.origin + b.pathname.replace(/\/[^/]*$/, '/') + s;
    }
    var m = s.match(/^([a-zA-Z][a-zA-Z0-9+.-]*:)\/\/([^/?#]+)([^?#]*)(\?[^#]*)?(#.*)?$/);
    if (!m) throw new Error('Invalid URL: ' + s);
    this.protocol = m[1].toLowerCase();
    this.host = m[2].toLowerCase();
    var colon = this.host.indexOf(':');
    this.hostname = colon >= 0 ? this.host.slice(0, colon) : this.host;
    this.port = colon >= 0 ? this.host.slice(colon + 1) : '';
    this.pathname = m[3] || '/';
    this.search = m[4] || '';
    this.hash = m[5] || '';
    this.origin = this.protocol + '//' + this.host;
    this.searchParams = new URLSearchParams(this.search);
  }
  URLPoly.prototype.toString = function () {
    var q = this.searchParams.toString();
    return this.origin + this.pathname + (q ? '?' + q : '') + this.hash;
  };
  if (typeof g.URL === 'undefined') g.URL = URLPoly;

  // AbortController / microtask-backed timers (prevents Boa sync recursion overflow on loops
  // such as allanime while bounding ticks so plugins cannot spin indefinitely).
  g.AbortController = function () {
    this.signal = { aborted: false, addEventListener: noop, removeEventListener: noop };
    var self = this;
    this.abort = function () { self.signal.aborted = true; };
  };
  var __nextTimerId = 1;
  var __cancelledTimers = Object.create(null);
  var __timerTicks = 0;
  var MAX_TIMER_TICKS = 4096;
  g.setTimeout = function (fn, delay) {
    if (typeof fn !== 'function') return 0;
    var id = __nextTimerId++;
    var args = Array.prototype.slice.call(arguments, 2);
    var ms = Number(delay);
    if (__timerTicks >= MAX_TIMER_TICKS) return id;
    __timerTicks++;
    if (typeof Promise !== 'undefined' && Promise.resolve) {
      Promise.resolve().then(function () {
        if (__cancelledTimers[id]) {
          delete __cancelledTimers[id];
          return;
        }
        if (Number.isFinite(ms) && ms > 0 && typeof g.__noxHostSleepMs === 'function') {
          try { g.__noxHostSleepMs(Math.min(ms, 1500)); } catch (_) {}
          if (__cancelledTimers[id]) {
            delete __cancelledTimers[id];
            return;
          }
        }
        try { fn.apply(undefined, args); } catch (_) {}
      });
    }
    return id;
  };
  g.clearTimeout = function (id) {
    if (id) __cancelledTimers[id] = true;
  };
  g.setInterval = function () { return 0; };
  g.clearInterval = noop;

  // Capture host fetch immediately inside closure so plugins cannot shadow it.
  var __hostFetchFull = typeof g.__noxHostFetchFull === 'function' ? g.__noxHostFetchFull : null;
  var __hostFetchText = typeof g.__noxHostFetchText === 'function' ? g.__noxHostFetchText : g.fetchText;

  function normalizeHeadersInput(h) {
    var out = {};
    if (!h) return out;
    if (typeof h.forEach === 'function' && typeof h.get === 'function') {
      h.forEach(function (v, k) { out[String(k)] = String(v); });
      return out;
    }
    if (Array.isArray(h)) {
      for (var i = 0; i < h.length; i++) {
        if (h[i] && h[i].length >= 2) out[String(h[i][0])] = String(h[i][1]);
      }
      return out;
    }
    if (typeof h === 'object') {
      var ks = Object.keys(h);
      for (var j = 0; j < ks.length; j++) out[ks[j]] = String(h[ks[j]]);
    }
    return out;
  }

  function decodeBase64ToArrayBuffer(b64, fallbackText) {
    var bin = '';
    if (b64) {
      bin = g.atob(String(b64));
    } else {
      bin = String(fallbackText || '');
    }
    var buf = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) buf[i] = bin.charCodeAt(i) & 0xff;
    return buf.buffer;
  }

  function makeResponse(raw) {
    var status = typeof raw.status === 'number' ? raw.status : 200;
    var hdrsLower = {};
    var srcHdrs = raw.headers || {};
    var ks = Object.keys(srcHdrs);
    for (var i = 0; i < ks.length; i++) {
      hdrsLower[String(ks[i]).toLowerCase()] = String(srcHdrs[ks[i]]);
    }
    var bodyText = raw.body !== undefined && raw.body !== null ? String(raw.body) : '';
    var bodyB64 = raw.bodyBase64 ? String(raw.bodyBase64) : '';
    return {
      ok: typeof raw.ok === 'boolean' ? raw.ok : (status >= 200 && status < 300),
      status: status,
      statusText: String(raw.statusText || (status === 200 ? 'OK' : '')),
      url: String(raw.url || ''),
      redirected: Boolean(raw.redirected),
      headers: {
        get: function (k) {
          var v = hdrsLower[String(k || '').toLowerCase()];
          return v !== undefined ? v : null;
        },
        has: function (k) {
          return String(k || '').toLowerCase() in hdrsLower;
        },
        entries: function () {
          return Object.keys(hdrsLower).map(function (k) { return [k, hdrsLower[k]]; });
        },
      },
      text: function () { return Promise.resolve(bodyText); },
      json: function () {
        try { return Promise.resolve(JSON.parse(bodyText)); }
        catch (e) { return Promise.reject(e); }
      },
      arrayBuffer: function () {
        try { return Promise.resolve(decodeBase64ToArrayBuffer(bodyB64, bodyText)); }
        catch (e) { return Promise.reject(e); }
      },
    };
  }

  // fetch() backed strictly by SSRF-guarded host bridge
  g.fetch = function (url, opts) {
    var o = opts || {};
    var method = String(o.method || 'GET').toUpperCase();
    var hdrs = normalizeHeadersInput(o.headers);
    var body = '';
    if (o.body !== undefined && o.body !== null) {
      body = (typeof o.body === 'string') ? o.body : (typeof o.body.toString === 'function' ? o.body.toString() : String(o.body));
    }
    var follow = String(o.redirect || 'follow').toLowerCase() !== 'manual';
    var target = (url && typeof url === 'object' && url.url) ? String(url.url) : String(url);
    try {
      if (__hostFetchFull) {
        var jsonResp = __hostFetchFull(target, method, JSON.stringify(hdrs), body, follow);
        var parsed = JSON.parse(String(jsonResp));
        return Promise.resolve(makeResponse(parsed));
      }
      var text = __hostFetchText(target, JSON.stringify(hdrs));
      return Promise.resolve(makeResponse({ ok: true, status: 200, statusText: 'OK', url: target, headers: {}, body: text }));
    } catch (e) {
      return Promise.reject(e);
    }
  };

  // Minimal clean-room HTML selector engine (`cheerio.load`)
  function parseAttrs(raw) {
    var attrs = {};
    var re = /([a-zA-Z0-9_:-]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?/g;
    var m;
    while ((m = re.exec(raw))) {
      attrs[m[1].toLowerCase()] = m[2] !== undefined ? m[2] : (m[3] !== undefined ? m[3] : (m[4] !== undefined ? m[4] : ''));
    }
    return attrs;
  }
  function decodeEntities(s) {
    return String(s || '')
      .replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>')
      .replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&nbsp;/g, ' ');
  }
  function parseHtmlNodes(html) {
    var nodes = [];
    var voidTags = { area:1, base:1, br:1, col:1, embed:1, hr:1, img:1, input:1, link:1, meta:1, param:1, source:1, track:1, wbr:1 };
    var root = { tag: '#root', attrs: {}, children: [], parent: null, text: '', rawHtml: String(html || '') };
    var stack = [root];
    var re = /<!--[\s\S]*?-->|<\/([a-zA-Z0-9_-]+)\s*>|<([a-zA-Z0-9_-]+)([^>]*)>|([^<]+)/g;
    var m;
    while ((m = re.exec(root.rawHtml))) {
      if (m[1]) {
        var closeTag = m[1].toLowerCase();
        for (var k = stack.length - 1; k > 0; k--) {
          if (stack[k].tag === closeTag) { stack.length = k; break; }
        }
      } else if (m[2]) {
        var tag = m[2].toLowerCase();
        var rawAttr = m[3] || '';
        var selfClose = /\/\s*$/.test(rawAttr) || !!voidTags[tag];
        var parentNode = stack[stack.length - 1];
        var node = { tag: tag, attrs: parseAttrs(rawAttr.replace(/\/\s*$/, '')), children: [], parent: parentNode, text: '' };
        parentNode.children.push(node);
        nodes.push(node);
        if (!selfClose) stack.push(node);
      } else if (m[4]) {
        var t = decodeEntities(m[4]);
        var p = stack[stack.length - 1];
        p.children.push({ tag: '#text', text: t, attrs: {}, children: [], parent: p });
      }
    }
    return { root: root, nodes: nodes };
  }
  function nodeText(n) {
    if (!n) return '';
    if (n.tag === '#text') return n.text;
    var out = '';
    for (var i = 0; i < n.children.length; i++) out += nodeText(n.children[i]);
    return out;
  }
  function elementSiblings(n) {
    if (!n || !n.parent) return [];
    var out = [];
    for (var i = 0; i < n.parent.children.length; i++) {
      var c = n.parent.children[i];
      if (c.tag !== '#text') out.push(c);
    }
    return out;
  }
  function matchSimple(n, sel) {
    if (!n || n.tag === '#text' || n.tag === '#root') return false;
    var rest = String(sel || '').trim();
    if (!rest) return false;
    var containsFilters = [];
    rest = rest.replace(/:contains\(\s*(?:"([^"]*)"|'([^']*)'|([^)]*))\s*\)/g, function (_all, a, b, c) {
      containsFilters.push(String(a !== undefined ? a : (b !== undefined ? b : (c || ''))));
      return '';
    });
    if (rest === '*') {
      for (var ci0 = 0; ci0 < containsFilters.length; ci0++) {
        if (nodeText(n).indexOf(containsFilters[ci0]) < 0) return false;
      }
      return true;
    }
    var tagM = rest.match(/^[a-zA-Z0-9_-]+/);
    if (tagM) {
      if (n.tag !== tagM[0].toLowerCase()) return false;
      rest = rest.slice(tagM[0].length);
    }
    var re = /#([a-zA-Z0-9_-]+)|\.([a-zA-Z0-9_-]+)|\[([a-zA-Z0-9_:-]+)(?:([*^$]?=)(?:"([^"]*)"|'([^']*)'|([^\]]*)))?\]/g;
    var m;
    var matchedAny = !!tagM || containsFilters.length > 0;
    while ((m = re.exec(rest))) {
      matchedAny = true;
      if (m[1]) {
        if (n.attrs.id !== m[1]) return false;
      } else if (m[2]) {
        var cls = ' ' + (n.attrs['class'] || '') + ' ';
        if (cls.indexOf(' ' + m[2] + ' ') < 0) return false;
      } else if (m[3]) {
        var aName = m[3].toLowerCase();
        if (!(aName in n.attrs)) return false;
        if (m[4]) {
          var expected = m[5] !== undefined ? m[5] : (m[6] !== undefined ? m[6] : m[7]);
          var actual = n.attrs[aName] || '';
          if (m[4] === '=' && actual !== expected) return false;
          if (m[4] === '*=' && actual.indexOf(expected) < 0) return false;
          if (m[4] === '^=' && actual.indexOf(expected) !== 0) return false;
          if (m[4] === '$=' && actual.slice(-expected.length) !== expected) return false;
        }
      }
    }
    for (var ci = 0; ci < containsFilters.length; ci++) {
      if (nodeText(n).indexOf(containsFilters[ci]) < 0) return false;
    }
    return matchedAny;
  }
  function collectDescendants(root, out) {
    for (var i = 0; i < root.children.length; i++) {
      var c = root.children[i];
      if (c.tag !== '#text') {
        out.push(c);
        collectDescendants(c, out);
      }
    }
  }
  function selectFrom(roots, selector) {
    var groups = String(selector || '').split(',');
    var found = [];
    for (var gi = 0; gi < groups.length; gi++) {
      var rawGroup = groups[gi].trim().replace(/\s*>\s*/g, ' > ');
      var parts = rawGroup.split(/\s+/).filter(Boolean);
      if (!parts.length) continue;
      var cur = roots.slice();
      var directOnly = false;
      for (var pi = 0; pi < parts.length; pi++) {
        if (parts[pi] === '>') { directOnly = true; continue; }
        var next = [];
        for (var ri = 0; ri < cur.length; ri++) {
          var candidates = [];
          if (directOnly) {
            for (var dc = 0; dc < cur[ri].children.length; dc++) {
              if (cur[ri].children[dc].tag !== '#text') candidates.push(cur[ri].children[dc]);
            }
          } else {
            collectDescendants(cur[ri], candidates);
          }
          for (var di = 0; di < candidates.length; di++) {
            if (matchSimple(candidates[di], parts[pi]) && next.indexOf(candidates[di]) < 0) {
              next.push(candidates[di]);
            }
          }
        }
        directOnly = false;
        cur = next;
      }
      for (var fi = 0; fi < cur.length; fi++) {
        if (found.indexOf(cur[fi]) < 0) found.push(cur[fi]);
      }
    }
    return found;
  }
  function nodeHtml(n) {
    if (!n) return '';
    if (n.tag === '#text') return n.text;
    if (n.tag === '#root') return n.rawHtml || n.children.map(nodeHtml).join('');
    var attrs = Object.keys(n.attrs || {}).map(function (k) {
      return ' ' + k + '="' + String(n.attrs[k]).replace(/"/g, '&quot;') + '"';
    }).join('');
    return '<' + n.tag + attrs + '>' + (n.children || []).map(nodeHtml).join('') + '</' + n.tag + '>';
  }
  function makeCheerio(parsed) {
    function wrap(list) {
      var obj = {
        length: list.length,
        _nodes: list,
        find: function (sel) { return wrap(selectFrom(list, sel)); },
        filter: function (fn) {
          if (typeof fn === 'function') {
            var out = [];
            for (var i = 0; i < list.length; i++) if (fn.call(list[i], i, list[i])) out.push(list[i]);
            return wrap(out);
          }
          if (typeof fn === 'string') {
            return wrap(list.filter(function (n) { return matchSimple(n, fn); }));
          }
          return wrap(list.slice());
        },
        is: function (sel) {
          if (!sel || !list.length) return false;
          var groups = String(sel).split(',');
          for (var i = 0; i < list.length; i++) {
            for (var gi = 0; gi < groups.length; gi++) {
              if (matchSimple(list[i], groups[gi].trim())) return true;
            }
          }
          return false;
        },
        parent: function (sel) {
          var out = [];
          for (var i = 0; i < list.length; i++) {
            var p = list[i].parent;
            if (p && p.tag !== '#root' && out.indexOf(p) < 0) {
              if (!sel || matchSimple(p, sel)) out.push(p);
            }
          }
          return wrap(out);
        },
        children: function (sel) {
          var out = [];
          for (var i = 0; i < list.length; i++) {
            for (var j = 0; j < list[i].children.length; j++) {
              var c = list[i].children[j];
              if (c.tag !== '#text' && out.indexOf(c) < 0) {
                if (!sel || matchSimple(c, sel)) out.push(c);
              }
            }
          }
          return wrap(out);
        },
        next: function (sel) {
          var out = [];
          for (var i = 0; i < list.length; i++) {
            var sibs = elementSiblings(list[i]);
            var idx = sibs.indexOf(list[i]);
            if (idx >= 0 && idx + 1 < sibs.length) {
              var nxt = sibs[idx + 1];
              if ((!sel || matchSimple(nxt, sel)) && out.indexOf(nxt) < 0) out.push(nxt);
            }
          }
          return wrap(out);
        },
        prev: function (sel) {
          var out = [];
          for (var i = 0; i < list.length; i++) {
            var sibs = elementSiblings(list[i]);
            var idx = sibs.indexOf(list[i]);
            if (idx > 0) {
              var prv = sibs[idx - 1];
              if ((!sel || matchSimple(prv, sel)) && out.indexOf(prv) < 0) out.push(prv);
            }
          }
          return wrap(out);
        },
        attr: function (k) { return list.length ? list[0].attrs[String(k).toLowerCase()] : undefined; },
        text: function () { return list.map(nodeText).join(''); },
        html: function () { return list.length ? (list[0].children || []).map(nodeHtml).join('') : ''; },
        first: function () { return wrap(list.length ? [list[0]] : []); },
        last: function () { return wrap(list.length ? [list[list.length - 1]] : []); },
        eq: function (idx) { return wrap(list[idx] ? [list[idx]] : []); },
        each: function (fn) {
          for (var i = 0; i < list.length; i++) fn.call(list[i], i, list[i]);
          return obj;
        },
        map: function (fn) {
          var out = [];
          for (var i = 0; i < list.length; i++) out.push(fn.call(list[i], i, list[i]));
          return { get: function () { return out; } };
        },
      };
      for (var i = 0; i < list.length; i++) obj[i] = list[i];
      return obj;
    }
    var $ = function (sel, ctx) {
      if (typeof sel === 'string') {
        if (ctx) {
          var roots = ctx._nodes ? ctx._nodes : (ctx.tag ? [ctx] : [parsed.root]);
          return wrap(selectFrom(roots, sel));
        }
        return wrap(selectFrom([parsed.root], sel));
      }
      if (sel && sel.tag) return wrap([sel]);
      return wrap([]);
    };
    $.text = function () { return nodeText(parsed.root); };
    $.html = function (el) {
      if (el && el._nodes && el._nodes.length) return nodeHtml(el._nodes[0]);
      if (el && el.tag) return nodeHtml(el);
      return nodeHtml(parsed.root);
    };
    return $;
  }
  var cheerioShim = { load: function (html) { return makeCheerio(parseHtmlNodes(html)); } };
  function bytesToHex(bytes) {
    var out = '';
    for (var i = 0; i < bytes.length; i++) out += ('0' + (bytes[i] & 0xff).toString(16)).slice(-2);
    return out;
  }
  function hexToBytes(hexStr) {
    var hs = String(hexStr || '').replace(/[^0-9a-fA-F]/g, '');
    var out = [];
    for (var i = 0; i + 1 < hs.length; i += 2) out.push(parseInt(hs.slice(i, i + 2), 16));
    return out;
  }
  function utf8ToHex(str) {
    var s = String(str == null ? '' : str);
    var out = '';
    for (var i = 0; i < s.length; i++) {
      var code = s.charCodeAt(i);
      if (code < 0x80) {
        out += ('0' + code.toString(16)).slice(-2);
      } else if (code < 0x800) {
        out += ('0' + (0xc0 | (code >> 6)).toString(16)).slice(-2);
        out += ('0' + (0x80 | (code & 0x3f)).toString(16)).slice(-2);
      } else if (code >= 0xd800 && code <= 0xdbff && i + 1 < s.length) {
        var lo = s.charCodeAt(++i);
        var cp = 0x10000 + (((code & 0x3ff) << 10) | (lo & 0x3ff));
        out += ('0' + (0xf0 | (cp >> 18)).toString(16)).slice(-2);
        out += ('0' + (0x80 | ((cp >> 12) & 0x3f)).toString(16)).slice(-2);
        out += ('0' + (0x80 | ((cp >> 6) & 0x3f)).toString(16)).slice(-2);
        out += ('0' + (0x80 | (cp & 0x3f)).toString(16)).slice(-2);
      } else {
        out += ('0' + (0xe0 | (code >> 12)).toString(16)).slice(-2);
        out += ('0' + (0x80 | ((code >> 6) & 0x3f)).toString(16)).slice(-2);
        out += ('0' + (0x80 | (code & 0x3f)).toString(16)).slice(-2);
      }
    }
    return out;
  }
  function hexToUtf8(hexStr) {
    var b = hexToBytes(hexStr);
    var out = '';
    for (var i = 0; i < b.length; ) {
      var c = b[i++];
      if (c < 0x80) {
        out += String.fromCharCode(c);
      } else if (c >= 0xc0 && c < 0xe0 && i < b.length) {
        out += String.fromCharCode(((c & 0x1f) << 6) | (b[i++] & 0x3f));
      } else if (c >= 0xe0 && c < 0xf0 && i + 1 < b.length) {
        var c2 = b[i++], c3 = b[i++];
        out += String.fromCharCode(((c & 0x0f) << 12) | ((c2 & 0x3f) << 6) | (c3 & 0x3f));
      } else if (c >= 0xf0 && i + 2 < b.length) {
        var b2 = b[i++], b3 = b[i++], b4 = b[i++];
        var cp = ((c & 0x07) << 18) | ((b2 & 0x3f) << 12) | ((b3 & 0x3f) << 6) | (b4 & 0x3f);
        cp -= 0x10000;
        out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
      }
    }
    return out;
  }
  function hexToBinaryStr(hexStr) {
    var b = hexToBytes(hexStr);
    var out = '';
    for (var i = 0; i < b.length; i++) out += String.fromCharCode(b[i]);
    return out;
  }
  function binaryStrToHex(bin) {
    var s = String(bin || ''), out = '';
    for (var i = 0; i < s.length; i++) out += ('0' + (s.charCodeAt(i) & 0xff).toString(16)).slice(-2);
    return out;
  }
  function makeWordArray(hexStr) {
    var h = String(hexStr || '').toLowerCase();
    return {
      _hex: h,
      sigBytes: Math.floor(h.length / 2),
      toString: function (enc) {
        if (!enc || enc === cryptoJsShim.enc.Hex) return h;
        if (enc === cryptoJsShim.enc.Utf8) return hexToUtf8(h);
        if (enc === cryptoJsShim.enc.Base64) return g.btoa(hexToBinaryStr(h));
        if (typeof enc.stringify === 'function') return enc.stringify(this);
        return h;
      },
    };
  }
  function wordOrStrToHex(v) {
    if (v && typeof v === 'object' && typeof v._hex === 'string') return v._hex;
    return utf8ToHex(v);
  }
  function sha256Bytes(inputBytes) {
    function rrot(v, n) { return (v >>> n) | (v << (32 - n)); }
    var K = [
      0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
      0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
      0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
      0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
      0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
      0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
      0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
      0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2
    ];
    var H = [0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19];
    var msg = inputBytes.slice();
    var bitLen = msg.length * 8;
    msg.push(0x80);
    while ((msg.length % 64) !== 56) msg.push(0);
    var hi = Math.floor(bitLen / 4294967296);
    var lo = bitLen >>> 0;
    msg.push((hi >>> 24) & 0xff, (hi >>> 16) & 0xff, (hi >>> 8) & 0xff, hi & 0xff);
    msg.push((lo >>> 24) & 0xff, (lo >>> 16) & 0xff, (lo >>> 8) & 0xff, lo & 0xff);
    var W = new Array(64);
    for (var i = 0; i < msg.length; i += 64) {
      for (var t = 0; t < 16; t++) {
        var j = i + t * 4;
        W[t] = ((msg[j] << 24) | (msg[j+1] << 16) | (msg[j+2] << 8) | msg[j+3]) >>> 0;
      }
      for (var t2 = 16; t2 < 64; t2++) {
        var s0 = (rrot(W[t2-15], 7) ^ rrot(W[t2-15], 18) ^ (W[t2-15] >>> 3)) >>> 0;
        var s1 = (rrot(W[t2-2], 17) ^ rrot(W[t2-2], 19) ^ (W[t2-2] >>> 10)) >>> 0;
        W[t2] = (W[t2-16] + s0 + W[t2-7] + s1) >>> 0;
      }
      var a = H[0], b = H[1], c = H[2], d = H[3], e = H[4], f = H[5], h7 = H[6], h8 = H[7];
      for (var t3 = 0; t3 < 64; t3++) {
        var S1 = (rrot(e, 6) ^ rrot(e, 11) ^ rrot(e, 25)) >>> 0;
        var ch = ((e & f) ^ ((~e) & h7)) >>> 0;
        var temp1 = (h8 + S1 + ch + K[t3] + W[t3]) >>> 0;
        var S0 = (rrot(a, 2) ^ rrot(a, 13) ^ rrot(a, 22)) >>> 0;
        var maj = ((a & b) ^ (a & c) ^ (b & c)) >>> 0;
        var temp2 = (S0 + maj) >>> 0;
        h8 = h7; h7 = f; f = e; e = (d + temp1) >>> 0; d = c; c = b; b = a; a = (temp1 + temp2) >>> 0;
      }
      H[0] = (H[0] + a) >>> 0; H[1] = (H[1] + b) >>> 0; H[2] = (H[2] + c) >>> 0; H[3] = (H[3] + d) >>> 0;
      H[4] = (H[4] + e) >>> 0; H[5] = (H[5] + f) >>> 0; H[6] = (H[6] + h7) >>> 0; H[7] = (H[7] + h8) >>> 0;
    }
    var out = [];
    for (var hi2 = 0; hi2 < 8; hi2++) {
      out.push((H[hi2] >>> 24) & 0xff, (H[hi2] >>> 16) & 0xff, (H[hi2] >>> 8) & 0xff, H[hi2] & 0xff);
    }
    return out;
  }
  function md5Bytes(inputBytes) {
    function rl(x, n) { return (x << n) | (x >>> (32 - n)); }
    function add(x, y) { return (x + y) | 0; }
    var k = [
      -680876936,-389564586,606105819,-1044525330,-176418897,1200080426,-1473231341,-45705983,
      1770035416,-1958414417,-42063,-1990404162,1804603682,-40341101,-1502002290,1236535329,
      -165796510,-1069501632,643717713,-373897302,-701558691,38016083,-660478335,-405537848,
      568446438,-1019803690,-187363961,1163531501,-1444681467,-51403784,1735328473,-1926607734,
      -378558,-2022574463,1839030562,-35309556,-1530992060,1272893353,-155497632,-1094730640,
      681279174,-358537222,-722521979,76029189,-640364487,-421815835,530742520,-995338651,
      -198630844,1126891415,-1416354905,-57434055,1700485571,-1894986606,-1051523,-2054922799,
      1873313359,-30611744,-1560198380,1309151649,-145523070,-1120210379,718787259,-343485551
    ];
    var s = [
      7,12,17,22,7,12,17,22,7,12,17,22,7,12,17,22,
      5,9,14,20,5,9,14,20,5,9,14,20,5,9,14,20,
      4,11,16,23,4,11,16,23,4,11,16,23,4,11,16,23,
      6,10,15,21,6,10,15,21,6,10,15,21,6,10,15,21
    ];
    var msg = inputBytes.slice();
    var origLen = msg.length;
    msg.push(0x80);
    while ((msg.length % 64) !== 56) msg.push(0);
    var bitLenLo = (origLen * 8) >>> 0;
    var bitLenHi = Math.floor((origLen * 8) / 0x100000000) >>> 0;
    for (var p = 0; p < 4; p++) msg.push((bitLenLo >>> (p * 8)) & 0xff);
    for (var q = 0; q < 4; q++) msg.push((bitLenHi >>> (q * 8)) & 0xff);
    var a0 = 0x67452301 | 0, b0 = 0xefcdab89 | 0, c0 = 0x98badcfe | 0, d0 = 0x10325476 | 0;
    for (var off = 0; off < msg.length; off += 64) {
      var M = new Array(16);
      for (var j = 0; j < 16; j++) {
        var o = off + j * 4;
        M[j] = msg[o] | (msg[o + 1] << 8) | (msg[o + 2] << 16) | (msg[o + 3] << 24);
      }
      var A = a0, B = b0, C = c0, D = d0;
      for (var i = 0; i < 64; i++) {
        var F, gIdx;
        if (i < 16) { F = (B & C) | ((~B) & D); gIdx = i; }
        else if (i < 32) { F = (D & B) | ((~D) & C); gIdx = (5 * i + 1) % 16; }
        else if (i < 48) { F = B ^ C ^ D; gIdx = (3 * i + 5) % 16; }
        else { F = C ^ (B | (~D)); gIdx = (7 * i) % 16; }
        F = add(add(add(F, A), k[i]), M[gIdx]);
        A = D; D = C; C = B; B = add(B, rl(F, s[i]));
      }
      a0 = add(a0, A); b0 = add(b0, B); c0 = add(c0, C); d0 = add(d0, D);
    }
    var out = [];
    var ws = [a0, b0, c0, d0];
    for (var wi = 0; wi < 4; wi++) {
      for (var bi = 0; bi < 4; bi++) out.push((ws[wi] >>> (bi * 8)) & 0xff);
    }
    return out;
  }
  function md5ToWordArray(msg) {
    var b = (msg && typeof msg === 'object' && typeof msg._hex === 'string') ? hexToBytes(msg._hex) : hexToBytes(utf8ToHex(msg));
    return makeWordArray(bytesToHex(md5Bytes(b)));
  }
  function hmacMd5ToWordArray(msg, key) {
    var kb = (key && typeof key === 'object' && typeof key._hex === 'string') ? hexToBytes(key._hex) : hexToBytes(utf8ToHex(key));
    if (kb.length > 64) kb = md5Bytes(kb);
    while (kb.length < 64) kb.push(0);
    var ipad = [], opad = [];
    for (var i = 0; i < 64; i++) { ipad.push(kb[i] ^ 0x36); opad.push(kb[i] ^ 0x5c); }
    var mb = (msg && typeof msg === 'object' && typeof msg._hex === 'string') ? hexToBytes(msg._hex) : hexToBytes(utf8ToHex(msg));
    var inner = md5Bytes(ipad.concat(mb));
    return makeWordArray(bytesToHex(md5Bytes(opad.concat(inner))));
  }
  var __hostSha256Hex = typeof g.__noxHostSha256Hex === 'function' ? g.__noxHostSha256Hex : null;
  var __hostAesDecryptHex = typeof g.__noxHostAesDecryptHex === 'function' ? g.__noxHostAesDecryptHex : null;
  var cryptoJsShim = {
    MD5: md5ToWordArray,
    HmacMD5: hmacMd5ToWordArray,
    enc: {
      Utf8: {
        parse: function (s) { return makeWordArray(utf8ToHex(s)); },
        stringify: function (w) {
          if (w && typeof w === 'object' && typeof w._hex === 'string') return hexToUtf8(w._hex);
          return String(w);
        },
      },
      Base64: {
        parse: function (s) { return makeWordArray(binaryStrToHex(g.atob(String(s || '')))); },
        stringify: function (w) {
          if (w && typeof w === 'object' && typeof w._hex === 'string') return g.btoa(hexToBinaryStr(w._hex));
          return g.btoa(String(w));
        },
      },
      Hex: {
        parse: function (s) { return makeWordArray(String(s || '').replace(/[^0-9a-fA-F]/g, '')); },
        stringify: function (w) {
          if (w && typeof w === 'object' && typeof w._hex === 'string') return w._hex;
          var str = String(w), out = '';
          for (var i = 0; i < str.length; i++) out += ('0' + str.charCodeAt(i).toString(16)).slice(-2);
          return out;
        },
      },
    },
    lib: {
      CipherParams: {
        create: function (cfg) {
          return Object.assign({}, cfg || {}, {
            toString: function (fmt) {
              if (fmt && typeof fmt.stringify === 'function') return fmt.stringify(this);
              return this.ciphertext ? this.ciphertext.toString(cryptoJsShim.enc.Base64) : '';
            },
          });
        },
      },
      WordArray: {
        create: function (words, sigBytes) {
          if (typeof words === 'string') return makeWordArray(words);
          var arr = Array.isArray(words) ? words : [];
          var h = '';
          for (var i = 0; i < arr.length; i++) {
            var u = arr[i] >>> 0;
            h += ('00000000' + u.toString(16)).slice(-8);
          }
          if (typeof sigBytes === 'number') h = h.slice(0, sigBytes * 2);
          return makeWordArray(h);
        },
      },
    },
    mode: { CTR: 'CTR', CBC: 'CBC' },
    pad: { NoPadding: 'NoPadding', Pkcs7: 'Pkcs7' },
    SHA256: function (msg) {
      if (__hostSha256Hex) {
        if (msg && typeof msg === 'object' && typeof msg._hex === 'string') {
          return makeWordArray(__hostSha256Hex(msg._hex, true));
        }
        return makeWordArray(__hostSha256Hex(String(msg == null ? '' : msg), false));
      }
      var input = (msg && typeof msg === 'object' && typeof msg._hex === 'string')
        ? hexToBytes(msg._hex)
        : hexToBytes(utf8ToHex(String(msg == null ? '' : msg)));
      return makeWordArray(bytesToHex(sha256Bytes(input)));
    },
    AES: {
      decrypt: function (cipher, key, cfg) {
        if (!__hostAesDecryptHex) throw new Error('AES host binding unavailable');
        var ctHex = '';
        if (typeof cipher === 'string') {
          ctHex = binaryStrToHex(g.atob(cipher));
        } else if (cipher && cipher.ciphertext && typeof cipher.ciphertext._hex === 'string') {
          ctHex = cipher.ciphertext._hex;
        } else if (cipher && typeof cipher._hex === 'string') {
          ctHex = cipher._hex;
        }
        var keyHex = wordOrStrToHex(key);
        var ivHex = cfg && cfg.iv ? wordOrStrToHex(cfg.iv) : '00000000000000000000000000000000';
        var mode = cfg && cfg.mode ? String(cfg.mode) : 'CBC';
        var pad = cfg && cfg.padding ? String(cfg.padding) : 'Pkcs7';
        return makeWordArray(__hostAesDecryptHex(ctHex, keyHex, ivHex, mode, pad));
      },
    },
  };
  cryptoJsShim.default = cryptoJsShim;
  g.cheerio = cheerioShim;
  g.CryptoJS = cryptoJsShim;

  // Clean-room UTF-8 TextEncoder / TextDecoder (required by real Nuvio JS providers e.g. 1Shows)
  if (typeof g.TextEncoder === 'undefined') {
    g.TextEncoder = function TextEncoder() {
      this.encoding = 'utf-8';
    };
    g.TextEncoder.prototype.encode = function (input) {
      var str = String(input == null ? '' : input);
      var bytes = [];
      for (var i = 0; i < str.length; i++) {
        var code = str.charCodeAt(i);
        if (code < 0x80) {
          bytes.push(code);
        } else if (code < 0x800) {
          bytes.push(0xc0 | (code >> 6), 0x80 | (code & 0x3f));
        } else if (code >= 0xd800 && code <= 0xdbff && i + 1 < str.length) {
          var next = str.charCodeAt(++i);
          var cp = 0x10000 + (((code & 0x3ff) << 10) | (next & 0x3ff));
          bytes.push(
            0xf0 | (cp >> 18),
            0x80 | ((cp >> 12) & 0x3f),
            0x80 | ((cp >> 6) & 0x3f),
            0x80 | (cp & 0x3f)
          );
        } else {
          bytes.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 0x3f), 0x80 | (code & 0x3f));
        }
      }
      return typeof Uint8Array !== 'undefined' ? new Uint8Array(bytes) : bytes;
    };
  }
  if (typeof g.TextDecoder === 'undefined') {
    g.TextDecoder = function TextDecoder(label) {
      this.encoding = String(label || 'utf-8').toLowerCase();
    };
    g.TextDecoder.prototype.decode = function (input) {
      if (input == null) return '';
      var bytes;
      if (typeof ArrayBuffer !== 'undefined' && input instanceof ArrayBuffer) {
        bytes = new Uint8Array(input);
      } else if (typeof Uint8Array !== 'undefined' && input instanceof Uint8Array) {
        bytes = input;
      } else if (input.buffer && typeof input.byteLength === 'number') {
        bytes = new Uint8Array(input.buffer, input.byteOffset || 0, input.byteLength);
      } else if (Array.isArray(input)) {
        bytes = input;
      } else {
        return String(input);
      }
      var out = '';
      var i = 0;
      while (i < bytes.length) {
        var b1 = bytes[i++] & 0xff;
        if (b1 < 0x80) {
          out += String.fromCharCode(b1);
        } else if ((b1 & 0xe0) === 0xc0 && i < bytes.length) {
          var b2 = bytes[i++] & 0xff;
          out += String.fromCharCode(((b1 & 0x1f) << 6) | (b2 & 0x3f));
        } else if ((b1 & 0xf0) === 0xe0 && i + 1 < bytes.length) {
          var e2 = bytes[i++] & 0xff;
          var e3 = bytes[i++] & 0xff;
          out += String.fromCharCode(((b1 & 0x0f) << 12) | ((e2 & 0x3f) << 6) | (e3 & 0x3f));
        } else if ((b1 & 0xf8) === 0xf0 && i + 2 < bytes.length) {
          var f2 = bytes[i++] & 0xff;
          var f3 = bytes[i++] & 0xff;
          var f4 = bytes[i++] & 0xff;
          var cp = ((b1 & 0x07) << 18) | ((f2 & 0x3f) << 12) | ((f3 & 0x3f) << 6) | (f4 & 0x3f);
          cp -= 0x10000;
          out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
        } else {
          out += '\ufffd';
        }
      }
      return out;
    };
  }

  if (typeof g.Buffer === 'undefined') {
    var makeBuf = function (raw) {
      return {
        _isNoxBuffer: true,
        length: raw.length,
        toString: function (targetEnc) {
          var te = String(targetEnc || 'utf8').toLowerCase();
          if (te === 'base64') return g.btoa(raw);
          if (te === 'hex') return binaryStrToHex(raw);
          return raw;
        },
      };
    };
    g.Buffer = {
      isBuffer: function (v) { return Boolean(v && v._isNoxBuffer); },
      alloc: function (n) { return makeBuf(new Array(Math.max(0, Number(n) || 0) + 1).join('\x00')); },
      from: function (input, enc) {
        var raw = '';
        if (typeof ArrayBuffer !== 'undefined' && input instanceof ArrayBuffer) {
          var u8 = new Uint8Array(input);
          for (var ai = 0; ai < u8.length; ai++) raw += String.fromCharCode(u8[ai]);
          return makeBuf(raw);
        }
        if (typeof Uint8Array !== 'undefined' && input instanceof Uint8Array) {
          for (var ui = 0; ui < input.length; ui++) raw += String.fromCharCode(input[ui]);
          return makeBuf(raw);
        }
        var e = String(enc || 'utf8').toLowerCase();
        raw = (e === 'base64') ? g.atob(String(input || '')) : String(input || '');
        if (e === 'hex') {
          var hs = raw.replace(/[^0-9a-fA-F]/g, '');
          var out = '';
          for (var i = 0; i + 1 < hs.length; i += 2) out += String.fromCharCode(parseInt(hs.slice(i, i + 2), 16));
          raw = out;
        }
        return makeBuf(raw);
      },
    };
  }
  g.require = function (mod) {
    var m = String(mod || '').toLowerCase();
    if (m === 'cheerio' || m === 'cheerio-without-node-native') return cheerioShim;
    if (m === 'crypto-js') return cryptoJsShim;
    if (m === 'crypto-js/sha256') return cryptoJsShim.SHA256;
    if (m === 'crypto-js/md5') return cryptoJsShim.MD5;
    if (m === 'crypto-js/aes') return cryptoJsShim.AES;
    if (m === 'crypto-js/hmac-md5') return cryptoJsShim.HmacMD5;
    if (m === 'crypto-js/enc-utf8') return cryptoJsShim.enc.Utf8;
    if (m === 'crypto-js/enc-hex') return cryptoJsShim.enc.Hex;
    if (m === 'crypto-js/enc-base64') return cryptoJsShim.enc.Base64;
    throw new Error('Module blocked by Project Nox sandbox: ' + mod);
  };
})(globalThis);
