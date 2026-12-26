/*
 * Ported from Orpheon (https://github.com/kota-zo/Orpheon),
 * base/extensions/src/main/resources/app/myspoti/extensions/prelude.js, GPL-3.0.
 */
// Runs before every extension. Gives it `myspoti`, the only door to the app, and closes the
// ones a reviewed script could use to change after review (code built from strings).
// The checks that matter (hosts, rights, sizes) are made by the app, in Kotlin: this file only
// shapes the API.
(function (host, global) {
  'use strict';
  var hooks = {};
  var listeners = {};
  var parse = function (text) { return text == null ? undefined : JSON.parse(text); };

  function response(r) {
    r.ok = r.status >= 200 && r.status < 300;
    r.json = function () { return JSON.parse(r.body); };
    return r;
  }

  // A request as the app reads it: a body that is not text is sent as JSON.
  function shape(r) {
    if (r == null || typeof r.url !== 'string') throw new TypeError('http.request({ url, method, headers, body })');
    var body = r.body;
    var headers = r.headers || {};
    if (body != null && typeof body !== 'string') {
      body = JSON.stringify(body);
      if (!Object.keys(headers).some(function (k) { return k.toLowerCase() === 'content-type'; })) {
        headers = Object.assign({ 'Content-Type': 'application/json' }, headers);
      }
    }
    return { url: r.url, method: r.method || 'GET', headers: headers, body: body == null ? undefined : body, timeout: r.timeout };
  }

  function request(r) { return response(parse(host.http(JSON.stringify(shape(r))))); }

  // Up to 4 requests sent together; the answers in the same order, { error } for one that failed.
  function all(list) {
    if (!Array.isArray(list)) throw new TypeError('http.all([{ url, method, headers, body }, ...])');
    return parse(host.httpAll(JSON.stringify(list.map(shape)))).map(function (r) { return r.error != null ? r : response(r); });
  }

  var myspoti = {
    apiVersion: 1,
    get locale() { return String(host.locale()); },
    extension: Object.freeze(parse(host.info())),

    provide: function (hook, fn) {
      if (typeof fn !== 'function') throw new TypeError('provide("' + hook + '", fn): fn must be a function');
      host.mayProvide(String(hook));
      hooks[hook] = fn;
    },

    on: function (event, fn) {
      if (typeof fn !== 'function') throw new TypeError('on("' + event + '", fn): fn must be a function');
      host.mayListen(String(event));
      (listeners[event] = listeners[event] || []).push(fn);
    },

    http: Object.freeze({
      request: request,
      all: all,
      get: function (url, options) { return request(Object.assign({}, options, { url: url, method: 'GET' })); },
      post: function (url, body, options) { return request(Object.assign({}, options, { url: url, method: 'POST', body: body })); },
    }),

    query: function (params) {
      return Object.keys(params || {}).filter(function (k) { return params[k] != null; })
        .map(function (k) { return encodeURIComponent(k) + '=' + encodeURIComponent(String(params[k])); }).join('&');
    },

    storage: Object.freeze({
      get: function (key) { return parse(host.storageGet(String(key))); },
      set: function (key, value) { host.storageSet(String(key), JSON.stringify(value === undefined ? null : value)); },
      remove: function (key) { host.storageRemove(String(key)); },
    }),

    settings: Object.freeze({
      get: function (key) { return parse(host.setting(String(key))); },
    }),

    player: Object.freeze({
      current: function () { return parse(host.nowPlaying()); },
      play: function () { return host.control('play', -1); },
      pause: function () { return host.control('pause', -1); },
      next: function () { return host.control('next', -1); },
      previous: function () { return host.control('previous', -1); },
      seek: function (ms) { return host.control('seek', Number(ms)); },
    }),

    notify: function (text) { host.notify(String(text)); },

    // Milliseconds left in the current hook's real budget, or null
    // when no hook deadline is running. The same budget is stated
    // as budgetMs in the hook input.
    timeLeft: function () {
      var ms = host.timeLeft();
      return ms < 0 ? null : ms;
    },

    sources: Object.freeze({ race: function (hook, query, lanes) {
      return parse(host.sourceRace(String(hook), JSON.stringify(query), JSON.stringify(lanes)));
    } }),
    // Only what this UMtify actually honours. Not advertised, because
    // not backed: 'status' probing, hardware attestation,
    // 'audio.ahead' (no caller ever asks ahead; the query field is
    // always false), 'settings.section' (settings render flat) and
    // 'results' (undefined). 'audio.expires' is backed: a stated
    // expiresInMs bounds how long the answer may be cached/reused.
    // 'audio.quality' is the download hook's quality argument.
    features: Object.freeze(['audio.manifest', 'audio.expires', 'audio.quality', 'audio.source', 'hook.budget', 'http.all', 'sources.race', 'util.sleep']),

    auth: Object.freeze({
      open: function (r) {
        if (r == null || typeof r.url !== 'string' || typeof r.callback !== 'string') throw new TypeError('auth.open({ url, callback })');
        return host.authOpen(r.url, r.callback, r.hidden === true);
      },
    }),

    attest: Object.freeze({
      enroll: function (challenge) { return parse(host.attestEnroll(String(challenge))); },
      publicKey: function () { return parse(host.attestPublicKey()); },
      sign: function (text) { return host.attestSign(String(text)); },
      reset: function () { host.attestReset(); },
    }),

    work: Object.freeze({
      whenOnline: function () { host.whenOnline(); },
    }),

    ui: Object.freeze({
      refresh: function (place) { host.refresh(String(place)); },
    }),

    page: Object.freeze({
      post: function (data) { host.pagePost(JSON.stringify(data === undefined ? null : data)); },
    }),

    log: function () {
      host.log(Array.prototype.map.call(arguments, function (a) {
        return typeof a === 'string' ? a : JSON.stringify(a);
      }).join(' '));
    },

    util: Object.freeze({
      sleep: function (ms) {
        if (typeof ms !== 'number' || !isFinite(ms) || ms < 0 || Math.floor(ms) !== ms) throw new TypeError('util.sleep: a non-negative integer number of milliseconds');
        host.util('sleep', String(Math.min(ms, 2000)));
      },
      base64Encode: function (text) { return host.util('base64Encode', String(text)); },
      base64Decode: function (text) { return host.util('base64Decode', String(text)); },
      md5: function (text) { return host.util('md5', String(text)); },
      sha1: function (text) { return host.util('sha1', String(text)); },
      sha256: function (text) { return host.util('sha256', String(text)); },
      hmacSha256: function (key, text) { return host.util('hmacSha256', String(key) + '\u0000' + String(text)); },
    }),
  };

  function dispatch(kind, name, args) {
    var input = parse(args);
    if (kind === 'hook') {
      var fn = hooks[name];
      if (!fn) return null;
      var out = fn(input);
      return out == null ? null : JSON.stringify(out);
    }
    (listeners[name] || []).forEach(function (fn) { fn(input); });
    return null;
  }

  var console = Object.freeze({ log: myspoti.log, info: myspoti.log, warn: myspoti.log, error: myspoti.log });
  var fixed = { writable: false, configurable: false, enumerable: false };
  Object.defineProperty(global, 'myspoti', Object.assign({ value: Object.freeze(myspoti) }, fixed));
  Object.defineProperty(global, 'console', Object.assign({ value: console }, fixed));
  Object.defineProperty(global, '__dispatch', Object.assign({ value: dispatch }, fixed));

  var MAX_STRING = 4 * 1024 * 1024;
  var MAX_INPUT = 8 * 1024 * 1024;
  function guard(proto, name, check) {
    var original = proto[name];
    if (typeof original !== 'function') return;
    Object.defineProperty(proto, name, {
      value: function () { check.apply(this, arguments); return original.apply(this, arguments); },
      writable: true, configurable: true, enumerable: false,
    });
  }
  function tooBig(what) { throw new RangeError(what + ': too large'); }
  guard(String.prototype, 'repeat', function (count) {
    if (String(this).length * Math.max(0, Number(count) || 0) > MAX_STRING) tooBig('String.prototype.repeat');
  });
  ['padStart', 'padEnd'].forEach(function (name) {
    guard(String.prototype, name, function (length) {
      if (Number(length) > MAX_STRING) tooBig('String.prototype.' + name);
    });
  });
  guard(Array.prototype, 'join', function (sep) {
    var s = sep === undefined ? 1 : String(sep).length;
    if (this.length * s > MAX_STRING) tooBig('Array.prototype.join');
  });
  var jsonParse = JSON.parse;
  Object.defineProperty(JSON, 'parse', {
    value: function (text, reviver) {
      if (typeof text === 'string' && text.length > MAX_INPUT) tooBig('JSON.parse');
      return jsonParse.call(JSON, text, reviver);
    },
    writable: true, configurable: true, enumerable: false,
  });
  ['exec', 'test'].forEach(function (name) {
    guard(RegExp.prototype, name, function (input) {
      if (String(input).length > MAX_INPUT / 4) tooBig('RegExp.prototype.' + name);
    });
  });
  ['match', 'matchAll', 'replace', 'replaceAll', 'search', 'split'].forEach(function (name) {
    guard(String.prototype, name, function () {
      if (String(this).length > MAX_INPUT / 4) tooBig('String.prototype.' + name);
    });
  });

  var refused = function Function() { throw new Error('code from strings is not allowed in extensions'); };
  refused.prototype = Function.prototype;
  Object.defineProperty(global, 'eval', Object.assign({ value: refused }, fixed));
  Object.defineProperty(Function.prototype, 'constructor', Object.assign({ value: refused }, fixed));
  Object.defineProperty(global, 'Function', Object.assign({ value: refused }, fixed));
  try {
    var generator = Object.getPrototypeOf(function* () {});
    Object.defineProperty(generator, 'constructor', Object.assign({ value: refused }, fixed));
  } catch (e) { /* no generators in this engine */ }
})(__host, this);
delete this.__host;
