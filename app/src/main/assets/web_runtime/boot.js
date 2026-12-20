/* APK Builder Pro — On-Device React / TypeScript / Vite Runtime */
(function () {
  "use strict";

  var sources = window.__APKSTUDIO_SOURCES__ || {};
  var assetPaths = window.__APKSTUDIO_ASSETS__ || [];
  var entryPath = window.__APKSTUDIO_ENTRY__ || "/src/main.tsx";
  var externalDeps = window.__APKSTUDIO_DEPS__ || {}; // { pkgName: versionOrEmpty }
  var pkgDepsList = window.__APKSTUDIO_EXTERNAL_IMPORTS__ || [];

  window.process = window.process || { env: { NODE_ENV: "production" } };
  if (!window.process.env) window.process.env = { NODE_ENV: "production" };
  var __apkEnv__ = {
    MODE: "production",
    BASE_URL: "/",
    PROD: true,
    DEV: false,
    SSR: false
  };
  window.__apkEnv__ = __apkEnv__;

  var ASSET_EXT_RE = /\.(png|jpe?g|gif|webp|svg|bmp|ico|avif|mp3|wav|ogg|oga|m4a|aac|flac|mp4|webm|woff2?|ttf|otf|wasm|glb|gltf|obj|csv|txt)(\?.*)?$/i;
  var CSS_EXT_RE = /\.(css|scss|sass|less)(\?.*)?$/i;
  var JSON_EXT_RE = /\.json(\?.*)?$/i;
  var TRY_EXTS = ["", ".tsx", ".ts", ".jsx", ".js", ".mjs", ".cjs", ".json", ".css",
    "/index.tsx", "/index.ts", "/index.jsx", "/index.js", "/index.mjs"];

  // Case-insensitive maps for Windows-packaged ZIPs
  var lowerSourceMap = {};
  Object.keys(sources).forEach(function (k) {
    lowerSourceMap[k.toLowerCase()] = k;
  });
  var lowerAssetMap = {};
  assetPaths.forEach(function (k) {
    lowerAssetMap[k.toLowerCase()] = k;
  });

  function showBootError(title, detail) {
    console.error("[APKStudio Runtime]", title, detail);
    try {
      var existing = document.getElementById("__apkstudio_err_overlay__");
      if (existing) {
        existing.textContent += "\n\n" + title + "\n" + detail;
        return;
      }
      var div = document.createElement("div");
      div.id = "__apkstudio_err_overlay__";
      div.style.cssText = [
        "position:fixed", "inset:0", "z-index:2147483647", "overflow:auto",
        "background:#0f172a", "color:#f8fafc", "padding:20px",
        "font-family:ui-monospace,SFMono-Regular,Menlo,monospace",
        "font-size:12px", "line-height:1.5", "white-space:pre-wrap"
      ].join(";");
      div.textContent = "⚠ " + title + "\n\n" + String(detail || "");
      (document.body || document.documentElement).appendChild(div);
    } catch (_) {}
  }

  function stripQuery(p) {
    var i = p.indexOf("?");
    if (i >= 0) p = p.slice(0, i);
    var h = p.indexOf("#");
    if (h >= 0) p = p.slice(0, h);
    return p;
  }

  function normalizePath(p) {
    p = stripQuery(String(p || "")).replace(/\\/g, "/");
    var isAbs = p.charAt(0) === "/";
    var parts = p.split("/");
    var out = [];
    for (var i = 0; i < parts.length; i++) {
      var seg = parts[i];
      if (!seg || seg === ".") continue;
      if (seg === "..") {
        if (out.length) out.pop();
      } else {
        out.push(seg);
      }
    }
    return (isAbs ? "/" : "/") + out.join("/");
  }

  function dirname(p) {
    var idx = p.lastIndexOf("/");
    return idx <= 0 ? "/" : p.slice(0, idx);
  }

  function resolveLocal(spec, fromFile) {
    var clean = stripQuery(spec).replace(/\\/g, "/");
    if (clean.indexOf("@/") === 0) {
      clean = "/src/" + clean.slice(2);
    } else if (clean.indexOf("~/") === 0) {
      clean = "/src/" + clean.slice(2);
    } else if (clean.charAt(0) === "/") {
      clean = normalizePath(clean);
    } else {
      var base = dirname(fromFile || "/");
      clean = normalizePath(base + "/" + clean);
    }

    // 1. Source module exact/extension lookup
    for (var i = 0; i < TRY_EXTS.length; i++) {
      var cand = clean + TRY_EXTS[i];
      if (Object.prototype.hasOwnProperty.call(sources, cand)) {
        return { kind: "source", path: cand };
      }
      var ci = lowerSourceMap[cand.toLowerCase()];
      if (ci) return { kind: "source", path: ci };
    }

    // 2. Static asset lookup (also check /public/<path>)
    var assetCand = clean.toLowerCase();
    if (lowerAssetMap[assetCand]) {
      return { kind: "asset", path: lowerAssetMap[assetCand] };
    }
    var pubCand = ("/public" + clean).toLowerCase();
    if (lowerAssetMap[pubCand]) {
      return { kind: "asset", path: lowerAssetMap[pubCand] };
    }

    // 3. Fallback if extension looks like a media/font/image asset
    if (ASSET_EXT_RE.test(clean)) {
      return { kind: "asset", path: clean };
    }
    return null;
  }

  var injectedCss = {};
  function injectCssText(key, cssText) {
    if (injectedCss[key]) return;
    injectedCss[key] = true;
    var cleaned = String(cssText || "")
      .replace(/@import\s+(?:url\()?["']tailwindcss(?:\/[^"']*)?["']\)?\s*;/gi, "")
      .replace(/@tailwind\s+(?:base|components|utilities|variants)\s*;/gi, "")
      .replace(/@plugin\s+["'][^"']+["']\s*;/gi, "");
    var style = document.createElement("style");
    style.setAttribute("data-apkstudio-css", key);
    style.textContent = cleaned;
    document.head.appendChild(style);
  }

  // ---- Built-in zero-network core shims ----
  var React = window.React;
  var ReactDOM = window.ReactDOM;

  function makeJsx(isStatic) {
    return function (type, config, maybeKey) {
      var props = {};
      var key = null;
      if (maybeKey !== undefined) key = "" + maybeKey;
      if (config != null) {
        if (config.key !== undefined) key = "" + config.key;
        for (var k in config) {
          if (Object.prototype.hasOwnProperty.call(config, k) && k !== "key") {
            props[k] = config[k];
          }
        }
      }
      if (key !== null) props.key = key;
      var children = props.children;
      if (children !== undefined) {
        delete props.children;
        if (isStatic && Array.isArray(children)) {
          return React.createElement.apply(React, [type, props].concat(children));
        }
        return React.createElement(type, props, children);
      }
      return React.createElement(type, props);
    };
  }

  var jsxRuntime = {
    __esModule: true,
    Fragment: React.Fragment,
    jsx: makeJsx(false),
    jsxs: makeJsx(true)
  };
  var jsxDevRuntime = {
    __esModule: true,
    Fragment: React.Fragment,
    jsxDEV: makeJsx(false)
  };

  function clsxImpl() {
    var out = [];
    function push(val) {
      if (!val) return;
      if (typeof val === "string" || typeof val === "number") {
        out.push(String(val));
      } else if (Array.isArray(val)) {
        for (var i = 0; i < val.length; i++) push(val[i]);
      } else if (typeof val === "object") {
        for (var k in val) {
          if (Object.prototype.hasOwnProperty.call(val, k) && val[k]) out.push(k);
        }
      }
    }
    for (var i = 0; i < arguments.length; i++) push(arguments[i]);
    return out.join(" ");
  }

  function makeIconFallback(name) {
    return function FallbackIcon(props) {
      var p = props || {};
      var size = p.size || 20;
      return React.createElement("svg", {
        width: size,
        height: size,
        viewBox: "0 0 24 24",
        fill: "none",
        stroke: p.color || "currentColor",
        strokeWidth: p.strokeWidth || 2,
        strokeLinecap: "round",
        strokeLinejoin: "round",
        className: p.className,
        style: p.style,
        "aria-label": name
      }, React.createElement("circle", { cx: 12, cy: 12, r: 9 }));
    };
  }

  var lucideFallbackProxy = typeof Proxy !== "undefined"
    ? new Proxy({ __esModule: true }, {
        get: function (target, prop) {
          if (prop === "__esModule") return true;
          if (prop === "default") return target;
          if (typeof prop === "string") {
            if (!target[prop]) target[prop] = makeIconFallback(prop);
            return target[prop];
          }
          return undefined;
        }
      })
    : { __esModule: true };

  var builtinModules = {
    "react": React,
    "react/jsx-runtime": jsxRuntime,
    "react/jsx-dev-runtime": jsxDevRuntime,
    "react-dom": ReactDOM,
    "react-dom/client": {
      __esModule: true,
      default: ReactDOM,
      createRoot: ReactDOM.createRoot,
      hydrateRoot: ReactDOM.hydrateRoot
    },
    "clsx": { __esModule: true, default: clsxImpl, clsx: clsxImpl },
    "classnames": clsxImpl,
    "tailwind-merge": {
      __esModule: true,
      twMerge: clsxImpl,
      twJoin: clsxImpl,
      default: clsxImpl
    },
    "@capacitor/core": {
      __esModule: true,
      Capacitor: {
        getPlatform: function () { return "android"; },
        isNativePlatform: function () { return false; },
        isPluginAvailable: function () { return false; },
        convertFileSrc: function (s) { return s; }
      },
      registerPlugin: function () { return {}; },
      WebPlugin: function () {}
    },
    "@capacitor/haptics": {
      __esModule: true,
      ImpactStyle: { Heavy: "HEAVY", Medium: "MEDIUM", Light: "LIGHT" },
      NotificationType: { Success: "SUCCESS", Warning: "WARNING", Error: "ERROR" },
      Haptics: {
        impact: function (o) { try { if (navigator.vibrate) navigator.vibrate(o && o.style === "HEAVY" ? 35 : 18); } catch (_) {} return Promise.resolve(); },
        notification: function () { try { if (navigator.vibrate) navigator.vibrate([20, 40, 20]); } catch (_) {} return Promise.resolve(); },
        vibrate: function (o) { try { if (navigator.vibrate) navigator.vibrate((o && o.duration) || 30); } catch (_) {} return Promise.resolve(); },
        selectionStart: function () { return Promise.resolve(); },
        selectionChanged: function () { return Promise.resolve(); },
        selectionEnd: function () { return Promise.resolve(); }
      }
    },
    "@capacitor/status-bar": {
      __esModule: true,
      Style: { Dark: "DARK", Light: "LIGHT", Default: "DEFAULT" },
      StatusBar: {
        setStyle: function () { return Promise.resolve(); },
        setBackgroundColor: function () { return Promise.resolve(); },
        hide: function () { return Promise.resolve(); },
        show: function () { return Promise.resolve(); },
        setOverlaysWebView: function () { return Promise.resolve(); }
      }
    },
    "@capacitor/splash-screen": {
      __esModule: true,
      SplashScreen: {
        hide: function () { return Promise.resolve(); },
        show: function () { return Promise.resolve(); }
      }
    },
    "@capacitor/app": {
      __esModule: true,
      App: {
        addListener: function () { return Promise.resolve({ remove: function () {} }); },
        removeAllListeners: function () { return Promise.resolve(); },
        exitApp: function () {},
        getInfo: function () { return Promise.resolve({ name: document.title || "App", id: "app", version: "1.0.0", build: "1" }); }
      }
    },
    "@capacitor/preferences": {
      __esModule: true,
      Preferences: {
        get: function (o) { return Promise.resolve({ value: localStorage.getItem(o.key) }); },
        set: function (o) { localStorage.setItem(o.key, o.value); return Promise.resolve(); },
        remove: function (o) { localStorage.removeItem(o.key); return Promise.resolve(); },
        clear: function () { localStorage.clear(); return Promise.resolve(); },
        keys: function () { return Promise.resolve({ keys: Object.keys(localStorage) }); }
      }
    },
    "@capacitor/share": {
      __esModule: true,
      Share: {
        canShare: function () { return Promise.resolve({ value: !!navigator.share }); },
        share: function (o) {
          if (navigator.share) return navigator.share(o).catch(function () {});
          return Promise.resolve({});
        }
      }
    },
    "@capacitor/toast": {
      __esModule: true,
      Toast: {
        show: function () { return Promise.resolve(); }
      }
    }
  };

  var externalCache = {}; // populated via dynamic import() from esm.sh before boot
  var moduleCache = {};

  function resolveExternalModule(spec) {
    if (Object.prototype.hasOwnProperty.call(builtinModules, spec)) return builtinModules[spec];
    if (Object.prototype.hasOwnProperty.call(externalCache, spec)) return externalCache[spec];
    if (spec.indexOf("lucide-react") === 0) return lucideFallbackProxy;
    return null;
  }

  function preprocessCode(code) {
    return String(code || "")
      .replace(/\bimport\.meta\.env\b/g, "window.__apkEnv__")
      .replace(/\bimport\.meta\.url\b/g, "window.location.href");
  }

  function transpileSource(filePath, rawCode) {
    if (!window.Babel) {
      throw new Error("Offline Babel compiler failed to load.");
    }
    var cleanPath = stripQuery(filePath);
    var isTs = /\.tsx?$/i.test(cleanPath);
    var isTsx = /\.tsx$/i.test(cleanPath);
    var source = preprocessCode(rawCode);
    var presets = [];
    if (isTs) {
      presets.push(["typescript", { isTSX: isTsx, allExtensions: true, allowDeclareFields: true }]);
    }
    presets.push(["react", { runtime: "automatic" }]);
    presets.push(["env", { modules: "commonjs", targets: { chrome: "87" } }]);
    return window.Babel.transform(source, {
      filename: cleanPath,
      presets: presets,
      sourceType: "module"
    }).code;
  }

  function loadModule(filePath) {
    if (Object.prototype.hasOwnProperty.call(moduleCache, filePath)) {
      return moduleCache[filePath].exports;
    }

    if (CSS_EXT_RE.test(filePath)) {
      injectCssText(filePath, sources[filePath]);
      moduleCache[filePath] = { exports: {} };
      return moduleCache[filePath].exports;
    }

    if (JSON_EXT_RE.test(filePath)) {
      var parsed = {};
      try { parsed = JSON.parse(sources[filePath] || "{}"); } catch (_) {}
      moduleCache[filePath] = { exports: parsed };
      return parsed;
    }

    var mod = { exports: {} };
    moduleCache[filePath] = mod;

    var compiled;
    try {
      compiled = transpileSource(filePath, sources[filePath]);
    } catch (err) {
      showBootError("Compile error in " + filePath, err && (err.message || err));
      throw err;
    }

    function localRequire(spec) {
      if (!spec) return {};
      // Data URL / http(s) URL
      if (/^(https?:|data:|blob:)/i.test(spec)) {
        return spec;
      }
      var isLocal = spec.charAt(0) === "." || spec.charAt(0) === "/" ||
        spec.indexOf("@/") === 0 || spec.indexOf("~/") === 0;
      if (!isLocal) {
        var extMod = resolveExternalModule(spec);
        if (extMod !== null) return extMod;
        console.warn("[APKStudio] Optional package unavailable offline:", spec);
        return {};
      }
      var resolved = resolveLocal(spec, filePath);
      if (!resolved) {
        console.warn("[APKStudio] Module not found:", spec, "from", filePath);
        return {};
      }
      if (resolved.kind === "asset") {
        // Return resolved URL relative to https://appassets.androidplatform.net/
        return resolved.path.charAt(0) === "/" ? resolved.path : "/" + resolved.path;
      }
      return loadModule(resolved.path);
    }

    try {
      var fn = new Function("require", "module", "exports", "__filename", "__dirname", compiled);
      fn(localRequire, mod, mod.exports, filePath, dirname(filePath));
    } catch (err) {
      showBootError("Runtime error in " + filePath, err && (err.stack || err.message || err));
      throw err;
    }
    return mod.exports;
  }

  function esmShUrl(spec) {
    // Handle subpath imports like "framer-motion/client"
    var pkgName = spec.charAt(0) === "@"
      ? spec.split("/").slice(0, 2).join("/")
      : spec.split("/")[0];
    var subPath = spec.slice(pkgName.length);
    var ver = externalDeps[pkgName];
    var verPart = ver ? "@" + String(ver).replace(/^[\^~>=<\s]+/, "") : "";
    // Strip ranges that esm.sh doesn't understand cleanly
    if (verPart.indexOf(" ") >= 0 || verPart.indexOf("*") >= 0 || verPart.indexOf("workspace:") >= 0) {
      verPart = "";
    }
    return "https://esm.sh/" + pkgName + verPart + subPath + "?deps=react@18.3.1,react-dom@18.3.1";
  }

  function preloadExternalDeps() {
    var needed = pkgDepsList.filter(function (spec) {
      if (!spec) return false;
      if (Object.prototype.hasOwnProperty.call(builtinModules, spec)) return false;
      if (spec.indexOf("@capacitor/") === 0) return false;
      if (spec.indexOf("virtual:") === 0) return false;
      return true;
    });
    if (!needed.length) return Promise.resolve();

    var tasks = needed.map(function (spec) {
      var url = esmShUrl(spec);
      return Promise.race([
        import(url).then(function (ns) {
          var wrapped = {};
          Object.keys(ns).forEach(function (k) { wrapped[k] = ns[k]; });
          if (wrapped.default !== undefined && wrapped.__esModule === undefined) {
            wrapped.__esModule = true;
          }
          externalCache[spec] = wrapped;
        }).catch(function (err) {
          console.warn("[APKStudio] Could not preload " + spec + " from " + url + ":", err && err.message);
        }),
        new Promise(function (resolve) { setTimeout(resolve, 6500); })
      ]);
    });
    return Promise.all(tasks);
  }

  function boot() {
    // Also inline any <link rel="stylesheet" href="/src/..."> found in local sources
    var links = document.querySelectorAll('link[rel="stylesheet"]');
    for (var i = 0; i < links.length; i++) {
      var href = links[i].getAttribute("href") || "";
      if (href && !/^(https?:|\/\/|data:)/i.test(href)) {
        var r = resolveLocal(href, "/index.html");
        if (r && r.kind === "source" && CSS_EXT_RE.test(r.path)) {
          injectCssText(r.path, sources[r.path]);
        }
      }
    }

    var resolvedEntry = resolveLocal(entryPath, "/index.html");
    if (!resolvedEntry || resolvedEntry.kind !== "source") {
      showBootError("Entry module not found", "Could not locate " + entryPath + " inside project.");
      return;
    }

    preloadExternalDeps().then(function () {
      try {
        loadModule(resolvedEntry.path);
      } catch (_) {}
    });
  }

  window.addEventListener("error", function (ev) {
    if (ev && ev.message && !document.getElementById("__apkstudio_err_overlay__")) {
      console.error("[APKStudio] Uncaught error:", ev.message, ev.filename, ev.lineno);
    }
  });

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", boot);
  } else {
    boot();
  }
})();
