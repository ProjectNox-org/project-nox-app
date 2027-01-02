package eu.kanade.tachiyomi.extension.novel.runtime

import android.util.Log
import androidx.annotation.Keep
import app.cash.quickjs.QuickJs
import java.io.Closeable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Structured logger for plugin compatibility issues.
 * Logs include plugin id, operation, capability, and failure category
 * to help debug compatibility issues with specific plugins.
 */
class CompatibilityLogger(
    private val pluginId: String,
) {
    fun logOperation(operation: String, capability: String, details: String? = null) {
        val message = buildString {
            append("plugin=$pluginId")
            append(" op=$operation")
            append(" cap=$capability")
            if (details != null) append(" details=$details")
        }
        Log.d(LOG_TAG, message)
    }

    fun logFailure(operation: String, capability: String, category: String, error: Throwable? = null) {
        val message = buildString {
            append("plugin=$pluginId")
            append(" op=$operation")
            append(" cap=$capability")
            append(" failure=$category")
            if (error != null) append(" error=${error.message}")
        }
        Log.e(LOG_TAG, message, error)
    }

    fun logCapabilityCheck(capability: String, supported: Boolean) {
        val message = buildString {
            append("plugin=$pluginId")
            append(" cap=$capability")
            append(" supported=$supported")
        }
        Log.i(LOG_TAG, message)
    }

    companion object {
        private const val LOG_TAG = "NovelCompatibility"
    }
}

/** Thrown when a plugin script exceeds its execution budget. */
class NovelJsTimeoutException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Thrown when a call targets a runtime that is closed or was abandoned after a timeout. */
class NovelJsRuntimeClosedException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

// Runtime boundary: keep QuickJS-specific details inside this class so callers only see the plugin API.
class NovelJsRuntime(
    private val pluginId: String,
    private val nativeApi: NativeApi,
    private val moduleRegistry: NovelJsModuleRegistry = NovelJsModuleRegistry(),
    private val defaultEvaluateTimeoutMs: Long = DEFAULT_EVALUATE_TIMEOUT_MS,
) : Closeable {

    private val compatibilityLogger = CompatibilityLogger(pluginId)

    @Volatile
    var released = false
        private set

    /**
     * Set when the runtime thread blew past a deadline. QuickJS cannot be safely
     * interrupted inside native code, so the handle is abandoned instead of being
     * closed from another thread while the worker may still be executing.
     */
    @Volatile
    private var wedged = false

    private val runtimeExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "NovelJsRuntime-$pluginId").apply { isDaemon = true }
    }

    private var quickJsHandle: QuickJs? = try {
        runOnRuntimeThread(timeoutMs = 15_000L) {
            val created = QuickJs.create()
            try {
                Log.i(LOG_TAG, "Using QuickJS runtime for plugin id=$pluginId")
                compatibilityLogger.logOperation("init", "runtime", "QuickJS")
                bindNativeApi(created, nativeApi, compatibilityLogger)
                created.evaluate(bootstrapScript, "novel-js-runtime-bootstrap.js")
                moduleRegistry.registerModules(created)
                compatibilityLogger.logOperation("init", "modules", "registered=${moduleRegistry.modules().size}")
                created
            } catch (t: Throwable) {
                runCatching { created.close() }
                throw t
            }
        }
    } catch (t: Throwable) {
        runtimeExecutor.shutdownNow()
        throw t
    }

    fun evaluate(
        script: String,
        fileName: String = "novel-plugin.js",
        timeoutMs: Long? = null,
    ): Any? {
        // Never wait forever on a plugin loop: always enforce a bounded deadline.
        return runOnRuntimeThread(timeoutMs ?: defaultEvaluateTimeoutMs) {
            val runtime = requireHandle()
            val value = try {
                runtime.evaluate(script, fileName)
            } catch (e: Exception) {
                // J2V8 surfaced non-primitive completion values as V8Value handles and
                // normalizeValue collapsed them to null. QuickJS instead throws when the
                // completion value cannot be marshalled to a JVM type, so map that specific
                // failure back to null and let genuine script errors propagate.
                if (isUnsupportedResultTypeError(e)) null else throw e
            }
            drainNativePendingJobs()
            normalizeValue(value)
        }
    }

    private fun drainNativePendingJobs(): Int {
        val method = executePendingJobMethod ?: return 0
        var count = 0
        while (count < 10_000) {
            val res = runCatching { method.invoke(quickJsHandle) }.getOrNull() ?: break
            val ran = when (res) {
                is Boolean -> res
                is Number -> res.toInt() > 0
                else -> false
            }
            if (!ran) break
            count++
        }
        return count
    }

    @Synchronized
    override fun close() {
        if (released) return
        if (wedged) {
            // The worker is still stuck in native JS code: never close the handle from
            // this thread (that can crash), just abandon it and reject later calls.
            Log.w(LOG_TAG, "Abandoning wedged QuickJS runtime for plugin id=$pluginId")
            quickJsHandle = null
            released = true
            runtimeExecutor.shutdownNow()
            return
        }
        try {
            runOnRuntimeThread(timeoutMs = CLOSE_TIMEOUT_MS) {
                runCatching { nativeApi.domReleaseAll() }
                    .onFailure { Log.w(LOG_TAG, "domReleaseAll failed while closing plugin id=$pluginId", it) }
                requireHandle().close()
                quickJsHandle = null
                Unit
            }
            // Only report the runtime as released once the native context is gone.
            released = true
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Timed out or failed closing QuickJS runtime for plugin id=$pluginId", e)
            quickJsHandle = null
            released = true
        } finally {
            runtimeExecutor.shutdownNow()
        }
    }

    private fun requireHandle(): QuickJs {
        if (released) throw NovelJsRuntimeClosedException("JS runtime already closed for plugin id=$pluginId")
        if (wedged) throw NovelJsRuntimeClosedException("JS runtime unusable after a timeout for plugin id=$pluginId")
        return quickJsHandle ?: throw NovelJsRuntimeClosedException("JS runtime handle unavailable for plugin id=$pluginId")
    }

    @Keep
    interface NativeApi {
        fun fetch(url: String, optionsJson: String?): String
        fun fetchBinary(url: String, optionsJson: String?): String
        fun fetchProto(url: String, configJson: String, optionsJson: String?): String
        fun storageGet(key: String): String?
        fun storageSet(key: String, value: String)
        fun storageRemove(key: String)
        fun storageClear()
        fun storageKeys(): String
        fun localStorageGet(key: String): String?
        fun localStorageSet(key: String, value: String)
        fun localStorageRemove(key: String)
        fun localStorageClear()
        fun localStorageKeys(): String
        fun sessionStorageGet(key: String): String?
        fun sessionStorageSet(key: String, value: String)
        fun sessionStorageRemove(key: String)
        fun sessionStorageClear()
        fun sessionStorageKeys(): String
        fun resolveUrl(url: String, base: String?): String
        fun getPathname(url: String): String
        fun select(html: String, selector: String): String
        fun aesGcmDecrypt(keyB64: String, ivB64: String, cipherB64: String): String
        fun urlEncode(value: String, charsetName: String?): String
        fun urlDecode(value: String, charsetName: String?): String

        // DOM Store methods
        fun domLoad(html: String): Int
        fun domSelect(handle: Int, selector: String): String
        fun domParent(handle: Int): Int
        fun domChildren(handle: Int, selector: String?): String
        fun domNext(handle: Int, selector: String?): Int
        fun domPrev(handle: Int, selector: String?): Int
        fun domNextAll(handle: Int, selector: String?): String
        fun domPrevAll(handle: Int, selector: String?): String
        fun domSiblings(handle: Int, selector: String?): String
        fun domClosest(handle: Int, selector: String): Int
        fun domContents(handle: Int): String
        fun domIs(handle: Int, selector: String): Boolean
        fun domHas(handle: Int, selector: String): Boolean
        fun domNot(handle: Int, selector: String): String
        fun domHtml(handle: Int): String
        fun domOuterHtml(handle: Int): String
        fun domXml(handle: Int): String
        fun domText(handle: Int): String
        fun domAttr(handle: Int, name: String): String?
        fun domSetAttr(handle: Int, name: String, value: String)
        fun domRemoveAttr(handle: Int, name: String)
        fun domAttrs(handle: Int): String
        fun domHasClass(handle: Int, className: String): Boolean
        fun domData(handle: Int, key: String): String?
        fun domVal(handle: Int): String?
        fun domTagName(handle: Int): String
        fun domIsTextNode(handle: Int): Boolean
        fun domReplaceWith(handle: Int, html: String)
        fun domBefore(handle: Int, html: String)
        fun domAfter(handle: Int, html: String)
        fun domAppend(handle: Int, html: String)
        fun domPrepend(handle: Int, html: String)
        fun domEmpty(handle: Int)
        fun domRemove(handle: Int)
        fun domAddClass(handle: Int, className: String)
        fun domRemoveClass(handle: Int, className: String)
        fun domRelease(handle: Int)
        fun domReleaseAll()

        // Console
        fun consoleLog(message: String)
        fun consoleError(message: String)
        fun consoleWarn(message: String)
    }

    private fun normalizeValue(value: Any?): Any? {
        return when (value) {
            null, is String, is Boolean, is Number -> value
            else -> null
        }
    }

    private fun isUnsupportedResultTypeError(error: Exception): Boolean {
        val message = error.message ?: return false
        return message.contains("marshal", ignoreCase = true) ||
            message.contains("cannot convert", ignoreCase = true)
    }

    private fun <T> runOnRuntimeThread(timeoutMs: Long? = null, block: () -> T): T {
        if (runtimeExecutor.isShutdown) {
            throw NovelJsRuntimeClosedException("JS runtime is shut down for plugin id=$pluginId")
        }
        val future = runtimeExecutor.submit<T> { block() }
        return try {
            if (timeoutMs != null) {
                future.get(timeoutMs, TimeUnit.MILLISECONDS)
            } else {
                future.get()
            }
        } catch (e: ExecutionException) {
            val cause = e.cause
            when (cause) {
                is RuntimeException -> throw cause
                is Error -> throw cause
                else -> throw RuntimeException(cause)
            }
        } catch (e: TimeoutException) {
            // Interrupt the worker and abandon the runtime: QuickJS cannot be
            // interrupted safely, so reusing the handle after this point is unsafe.
            future.cancel(true)
            wedged = true
            runtimeExecutor.shutdownNow()
            throw NovelJsTimeoutException(
                "JS runtime call timed out after ${timeoutMs ?: 0L}ms for plugin id=$pluginId",
                e,
            )
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            wedged = true
            runtimeExecutor.shutdownNow()
            throw NovelJsRuntimeClosedException("JS runtime call interrupted for plugin id=$pluginId", e)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            throw NovelJsRuntimeClosedException("JS runtime rejected the call for plugin id=$pluginId", e)
        }
    }

    companion object {
        private const val LOG_TAG = "NovelJsRuntime"
        private const val DEFAULT_EVALUATE_TIMEOUT_MS = 10_000L
        private const val CLOSE_TIMEOUT_MS = 2_000L

        private val executePendingJobMethod = runCatching {
            QuickJs::class.java.methods.firstOrNull {
                (it.name == "executePendingJob" || it.name == "executePendingJobs") && it.parameterCount == 0
            }
        }.getOrNull()

        internal val bootstrapScript = listOf(
            NovelJsPromiseShim.script,
            """
                (function(global) {
                  var __modules = {};
                  var __moduleFactories = {};
                  global.__defineModule = function(name, factory) {
                    __moduleFactories[name] = factory;
                  };
                  global.require = function(name) {
                    var key = String(name || "");
                    if (__modules[key]) return __modules[key].exports;
                    var candidates = [key];
                    var stripped = key.replace(/\.(?:[cm]?js|ts)$/i, "");
                    if (stripped !== key) candidates.push(stripped);
                    var baseCount = candidates.length;
                    for (var i = 0; i < baseCount; i++) {
                      var c = candidates[i];
                      if (c.indexOf("@/lib/") === 0) candidates.push("@libs/" + c.substring(6));
                      else if (c.indexOf("@/libs/") === 0) candidates.push("@libs/" + c.substring(7));
                      else if (c.indexOf("@libs/") === 0) candidates.push("@/lib/" + c.substring(6));
                    }
                    for (var j = 0; j < candidates.length; j++) {
                      var cand = candidates[j];
                      if (__modules[cand]) {
                        __modules[key] = __modules[cand];
                        return __modules[cand].exports;
                      }
                      var factory = __moduleFactories[cand];
                      if (factory) {
                        var module = { exports: {} };
                        __modules[cand] = module;
                        __modules[key] = module;
                        factory(module, module.exports);
                        return module.exports;
                      }
                    }
                    throw new Error("Module not found: " + name);
                  };
                  function FormData() { this.__formDataEntries = []; }
                  FormData.prototype.append = function(key, value) {
                    this.__formDataEntries.push({ key: String(key), value: String(value) });
                  };
                  global.FormData = FormData;
                  function URLSearchParams(init) {
                    this._entries = [];
                    if (typeof init === "string") {
                      var pairs = init.split("&");
                      for (var i = 0; i < pairs.length; i++) {
                        if (!pairs[i]) continue;
                        var parts = pairs[i].split("=");
                        var key = decodeURIComponent(parts[0] || "");
                        var value = decodeURIComponent(parts.slice(1).join("=") || "");
                        this._entries.push([key, value]);
                      }
                    } else if (init && typeof init === "object") {
                      for (var key in init) {
                        if (Object.prototype.hasOwnProperty.call(init, key)) {
                          this._entries.push([String(key), String(init[key])]);
                        }
                      }
                    }
                  }
                  URLSearchParams.prototype.append = function(key, value) {
                    this._entries.push([String(key), String(value)]);
                  };
                  URLSearchParams.prototype.set = function(key, value) {
                    var k = String(key);
                    var v = String(value);
                    var replaced = false;
                    var filtered = [];
                    for (var i = 0; i < this._entries.length; i++) {
                      var entry = this._entries[i];
                      if (entry[0] === k) {
                        if (!replaced) {
                          filtered.push([k, v]);
                          replaced = true;
                        }
                      } else {
                        filtered.push(entry);
                      }
                    }
                    if (!replaced) filtered.push([k, v]);
                    this._entries = filtered;
                  };
                  URLSearchParams.prototype.get = function(key) {
                    var k = String(key);
                    for (var i = 0; i < this._entries.length; i++) {
                      if (this._entries[i][0] === k) return this._entries[i][1];
                    }
                    return null;
                  };
                  URLSearchParams.prototype.has = function(key) {
                    var k = String(key);
                    for (var i = 0; i < this._entries.length; i++) {
                      if (this._entries[i][0] === k) return true;
                    }
                    return false;
                  };
                  URLSearchParams.prototype.delete = function(key) {
                    var k = String(key);
                    var filtered = [];
                    for (var i = 0; i < this._entries.length; i++) {
                      if (this._entries[i][0] !== k) filtered.push(this._entries[i]);
                    }
                    this._entries = filtered;
                  };
                  URLSearchParams.prototype.toString = function() {
                    return this._entries
                      .map(function(entry) {
                        return encodeURIComponent(entry[0]) + "=" + encodeURIComponent(entry[1]);
                      })
                      .join("&");
                  };
                  global.URLSearchParams = URLSearchParams;

                  var B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
                  function btoaPolyfill(input) {
                    var str = String(input);
                    var out = "";
                    for (var i = 0; i < str.length; i += 3) {
                      var c1 = str.charCodeAt(i);
                      var c2 = i + 1 < str.length ? str.charCodeAt(i + 1) : NaN;
                      var c3 = i + 2 < str.length ? str.charCodeAt(i + 2) : NaN;
                      if (c1 > 255 || c2 > 255 || c3 > 255) {
                        throw new Error("btoa: invalid character");
                      }
                      var e1 = c1 >> 2;
                      var e2 = ((c1 & 3) << 4) | (isNaN(c2) ? 0 : (c2 >> 4));
                      var e3 = isNaN(c2) ? 64 : (((c2 & 15) << 2) | (isNaN(c3) ? 0 : (c3 >> 6)));
                      var e4 = isNaN(c3) ? 64 : (c3 & 63);
                      out += B64_ALPHABET.charAt(e1) + B64_ALPHABET.charAt(e2) +
                        (e3 === 64 ? "=" : B64_ALPHABET.charAt(e3)) +
                        (e4 === 64 ? "=" : B64_ALPHABET.charAt(e4));
                    }
                    return out;
                  }
                  function atobPolyfill(input) {
                    var str = String(input).replace(/[\t\n\f\r ]+/g, "");
                    if (str.length % 4 === 1) throw new Error("atob: invalid input");
                    str = str.replace(/=+$/, "");
                    var out = "";
                    var buffer = 0;
                    var bits = 0;
                    for (var i = 0; i < str.length; i++) {
                      var idx = B64_ALPHABET.indexOf(str.charAt(i));
                      if (idx === -1) throw new Error("atob: invalid character");
                      buffer = (buffer << 6) | idx;
                      bits += 6;
                      if (bits >= 8) {
                        bits -= 8;
                        out += String.fromCharCode((buffer >> bits) & 255);
                      }
                    }
                    return out;
                  }
                  if (typeof global.btoa !== "function") global.btoa = btoaPolyfill;
                  if (typeof global.atob !== "function") global.atob = atobPolyfill;

                  function TextEncoderPolyfill() {}
                  TextEncoderPolyfill.prototype.encode = function(input) {
                    var text = String(input == null ? "" : input);
                    var bytes = [];
                    for (var i = 0; i < text.length; i++) {
                      var code = text.codePointAt(i);
                      if (code > 0xffff) i++;
                      if (code < 0x80) bytes.push(code);
                      else if (code < 0x800) bytes.push(0xc0 | (code >> 6), 0x80 | (code & 63));
                      else if (code < 0x10000) bytes.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 63), 0x80 | (code & 63));
                      else bytes.push(0xf0 | (code >> 18), 0x80 | ((code >> 12) & 63), 0x80 | ((code >> 6) & 63), 0x80 | (code & 63));
                    }
                    return new Uint8Array(bytes);
                  };
                  function TextDecoderPolyfill(label, options) {
                    this.encoding = String(label || "utf-8").trim().toLowerCase();
                    this.ignoreBOM = !!(options && options.ignoreBOM);
                  }
                  TextDecoderPolyfill._cp1252 = [
                    0x20AC,0x0081,0x201A,0x0192,0x201E,0x2026,0x2020,0x2021,
                    0x02C6,0x2030,0x0160,0x2039,0x0152,0x008D,0x017D,0x008F,
                    0x0090,0x2018,0x2019,0x201C,0x201D,0x2022,0x2013,0x2014,
                    0x02DC,0x2122,0x0161,0x203A,0x0153,0x009D,0x017E,0x0178
                  ];
                  TextDecoderPolyfill.prototype.decode = function(input) {
                    if (input == null) return "";
                    var bytes;
                    if (input instanceof Uint8Array) {
                      bytes = input;
                    } else if (typeof ArrayBuffer !== "undefined" && ArrayBuffer.isView && ArrayBuffer.isView(input)) {
                      bytes = new Uint8Array(input.buffer, input.byteOffset, input.byteLength);
                    } else if (typeof ArrayBuffer !== "undefined" && input instanceof ArrayBuffer) {
                      bytes = new Uint8Array(input);
                    } else {
                      bytes = new Uint8Array(input.buffer || input);
                    }
                    var enc = this.encoding;
                    var out = "";
                    var i = 0;
                    if (enc === "iso-8859-1" || enc === "latin1" || enc === "latin-1" || enc === "ascii" || enc === "us-ascii") {
                      while (i < bytes.length) {
                        out += String.fromCharCode(bytes[i++] & 0xFF);
                      }
                      return out;
                    }
                    if (enc === "windows-1252" || enc === "cp1252") {
                      var tbl = TextDecoderPolyfill._cp1252;
                      while (i < bytes.length) {
                        var c = bytes[i++] & 0xFF;
                        out += String.fromCharCode(c >= 0x80 && c <= 0x9F ? tbl[c - 0x80] : c);
                      }
                      return out;
                    }
                    if (!this.ignoreBOM && bytes.length >= 3 && bytes[0] === 0xEF && bytes[1] === 0xBB && bytes[2] === 0xBF) {
                      i = 3;
                    }
                    while (i < bytes.length) {
                      var b = bytes[i++];
                      var code;
                      if (b < 0x80) {
                        code = b;
                      } else if ((b & 0xe0) === 0xc0) {
                        if (i >= bytes.length || (bytes[i] & 0xc0) !== 0x80) code = 0xfffd;
                        else code = ((b & 31) << 6) | (bytes[i++] & 63);
                      } else if ((b & 0xf0) === 0xe0) {
                        if (i + 1 >= bytes.length || (bytes[i] & 0xc0) !== 0x80 || (bytes[i + 1] & 0xc0) !== 0x80) code = 0xfffd;
                        else code = ((b & 15) << 12) | ((bytes[i++] & 63) << 6) | (bytes[i++] & 63);
                      } else if ((b & 0xf8) === 0xf0) {
                        if (i + 2 >= bytes.length || (bytes[i] & 0xc0) !== 0x80 || (bytes[i + 1] & 0xc0) !== 0x80 || (bytes[i + 2] & 0xc0) !== 0x80) code = 0xfffd;
                        else code = ((b & 7) << 18) | ((bytes[i++] & 63) << 12) | ((bytes[i++] & 63) << 6) | (bytes[i++] & 63);
                      } else {
                        code = 0xfffd;
                      }
                      if (code > 0xffff) {
                        code -= 0x10000;
                        out += String.fromCharCode(0xd800 + (code >> 10), 0xdc00 + (code & 0x3ff));
                      } else {
                        out += String.fromCharCode(code);
                      }
                    }
                    return out;
                  };
                  if (typeof global.TextEncoder !== "function") global.TextEncoder = TextEncoderPolyfill;
                  if (typeof global.TextDecoder !== "function") global.TextDecoder = TextDecoderPolyfill;

                  function Headers(init) {
                    this._headers = {};
                    if (init) {
                      if (typeof Headers !== "undefined" && init instanceof Headers) {
                        init.forEach(function(value, key) {
                          this._headers[key.toLowerCase()] = String(value);
                        }, this);
                      } else if (Array.isArray(init)) {
                        for (var i = 0; i < init.length; i++) {
                          this.append(init[i][0], init[i][1]);
                        }
                      } else if (init && typeof init === "object") {
                        for (var key in init) {
                          if (Object.prototype.hasOwnProperty.call(init, key)) {
                            this.append(key, init[key]);
                          }
                        }
                      }
                    }
                  }
                  Headers.prototype.get = function(name) {
                    var key = String(name).toLowerCase();
                    return Object.prototype.hasOwnProperty.call(this._headers, key) ? this._headers[key] : null;
                  };
                  Headers.prototype.set = function(name, value) {
                    this._headers[String(name).toLowerCase()] = String(value);
                  };
                  Headers.prototype.append = function(name, value) {
                    var key = String(name).toLowerCase();
                    if (Object.prototype.hasOwnProperty.call(this._headers, key)) {
                      this._headers[key] += ", " + String(value);
                    } else {
                      this._headers[key] = String(value);
                    }
                  };
                  Headers.prototype.has = function(name) {
                    return Object.prototype.hasOwnProperty.call(this._headers, String(name).toLowerCase());
                  };
                  Headers.prototype.delete = function(name) {
                    delete this._headers[String(name).toLowerCase()];
                  };
                  Headers.prototype.forEach = function(callback, thisArg) {
                    for (var key in this._headers) {
                      if (Object.prototype.hasOwnProperty.call(this._headers, key)) {
                        callback.call(thisArg, this._headers[key], key, this);
                      }
                    }
                  };
                  Headers.prototype.keys = function() {
                    var result = [];
                    for (var key in this._headers) {
                      if (Object.prototype.hasOwnProperty.call(this._headers, key)) result.push(key);
                    }
                    return result;
                  };
                  Headers.prototype.toJSON = function() {
                    var result = {};
                    for (var key in this._headers) {
                      if (Object.prototype.hasOwnProperty.call(this._headers, key)) {
                        result[key] = this._headers[key];
                      }
                    }
                    return result;
                  };
                  global.Headers = Headers;

                  function __parseUrlFields(self, resolved) {
                    var str = String(resolved || '');
                    var qi = str.indexOf('?');
                    var hi = str.indexOf('#');
                    var qValid = qi >= 0 && (hi < 0 || qi < hi);
                    var query = '';
                    if (qValid) {
                      self._baseUrl = str.substring(0, qi);
                      var qEnd = hi >= 0 ? hi : str.length;
                      query = str.substring(qi + 1, qEnd);
                      self._fragment = hi >= 0 ? str.substring(hi) : '';
                    } else if (hi >= 0) {
                      self._baseUrl = str.substring(0, hi);
                      self._fragment = str.substring(hi);
                    } else {
                      self._baseUrl = str;
                      self._fragment = '';
                    }
                    self.searchParams = new URLSearchParams(query);
                    self.pathname = __native.getPathname(str);
                    var m = self._baseUrl.match(/^([a-z][a-z0-9+.-]*:)\/\/([^\/?#]*)(.*)$/i);
                    if (m) {
                      self.protocol = m[1].toLowerCase();
                      var authority = m[2] || '';
                      var atIdx = authority.lastIndexOf('@');
                      var userinfo = atIdx >= 0 ? authority.substring(0, atIdx) : '';
                      var hostPart = atIdx >= 0 ? authority.substring(atIdx + 1) : authority;
                      if (userinfo) {
                        var colonU = userinfo.indexOf(':');
                        self.username = colonU >= 0 ? userinfo.substring(0, colonU) : userinfo;
                        self.password = colonU >= 0 ? userinfo.substring(colonU + 1) : '';
                      } else {
                        self.username = '';
                        self.password = '';
                      }
                      if (hostPart.charAt(0) === '[') {
                        var closeB = hostPart.indexOf(']');
                        if (closeB >= 0) {
                          var ipv6 = hostPart.substring(0, closeB + 1).toLowerCase();
                          var rest = hostPart.substring(closeB + 1);
                          self.hostname = ipv6;
                          self.port = rest.charAt(0) === ':' ? rest.substring(1) : '';
                          self.host = self.port ? (ipv6 + ':' + self.port) : ipv6;
                        } else {
                          self.hostname = hostPart.toLowerCase();
                          self.port = '';
                          self.host = self.hostname;
                        }
                      } else {
                        var colonP = hostPart.lastIndexOf(':');
                        if (colonP >= 0) {
                          self.hostname = hostPart.substring(0, colonP).toLowerCase();
                          self.port = hostPart.substring(colonP + 1);
                          self.host = self.port ? (self.hostname + ':' + self.port) : self.hostname;
                        } else {
                          self.hostname = hostPart.toLowerCase();
                          self.port = '';
                          self.host = self.hostname;
                        }
                      }
                      self.origin = self.host ? (self.protocol + '//' + self.host) : 'null';
                      if (!self.pathname) self.pathname = m[3] || '/';
                    } else {
                      var sm = self._baseUrl.match(/^([a-z][a-z0-9+.-]*:)/i);
                      self.protocol = sm ? sm[1].toLowerCase() : '';
                      self.username = '';
                      self.password = '';
                      self.hostname = '';
                      self.port = '';
                      self.host = '';
                      self.origin = 'null';
                    }
                  }
                  function URL(input, base) {
                    var resolved = __native.resolveUrl(String(input), base != null ? String(base) : null);
                    __parseUrlFields(this, resolved);
                  }
                  URL.prototype.toString = function() {
                    var qs = this.searchParams.toString();
                    return this._baseUrl + (qs ? '?' + qs : '') + this._fragment;
                  };
                  URL.prototype.valueOf = function() {
                    return this.toString();
                  };
                  URL.prototype.toJSON = function() {
                    return this.toString();
                  };
                  Object.defineProperty(URL.prototype, 'search', {
                    get: function() {
                      var qs = this.searchParams.toString();
                      return qs ? '?' + qs : '';
                    },
                    set: function(v) {
                      var raw = String(v == null ? '' : v);
                      this.searchParams = new URLSearchParams(raw.charAt(0) === '?' ? raw.substring(1) : raw);
                    },
                    configurable: true,
                    enumerable: true
                  });
                  Object.defineProperty(URL.prototype, 'hash', {
                    get: function() { return this._fragment || ''; },
                    set: function(v) {
                      var s = String(v == null ? '' : v);
                      this._fragment = s ? (s.charAt(0) === '#' ? s : '#' + s) : '';
                    },
                    configurable: true,
                    enumerable: true
                  });
                  Object.defineProperty(URL.prototype, 'href', {
                    get: function() { return this.toString(); },
                    set: function(v) { __parseUrlFields(this, __native.resolveUrl(String(v), null)); },
                    configurable: true,
                    enumerable: true
                  });
                  global.URL = URL;

                  global.console = {
                    log: function() {
                      var args = [];
                      for (var i = 0; i < arguments.length; i++) {
                        try { args.push(String(arguments[i])); } catch(e) { args.push('[object]'); }
                      }
                      __native.consoleLog(args.join(' '));
                    },
                    error: function() {
                      var args = [];
                      for (var i = 0; i < arguments.length; i++) {
                        try { args.push(String(arguments[i])); } catch(e) { args.push('[object]'); }
                      }
                      __native.consoleError(args.join(' '));
                    },
                    warn: function() {
                      var args = [];
                      for (var i = 0; i < arguments.length; i++) {
                        try { args.push(String(arguments[i])); } catch(e) { args.push('[object]'); }
                      }
                      __native.consoleWarn(args.join(' '));
                    },
                    info: function() {
                      var args = [];
                      for (var i = 0; i < arguments.length; i++) {
                        try { args.push(String(arguments[i])); } catch(e) { args.push('[object]'); }
                      }
                      __native.consoleLog(args.join(' '));
                    },
                    debug: function() {}
                  };

                  if (!Array.prototype.flat) {
                    Array.prototype.flat = function(depth) {
                      depth = depth === undefined ? 1 : Math.floor(Number(depth));
                      if (depth < 1) return this.slice();
                      return this.reduce(function(acc, val) {
                        if (Array.isArray(val) && depth > 0) {
                          acc.push.apply(acc, val.flat(depth - 1));
                        } else {
                          acc.push(val);
                        }
                        return acc;
                      }, []);
                    };
                  }
                  if (!Array.prototype.flatMap) {
                    Array.prototype.flatMap = function(fn, thisArg) {
                      return this.map(fn, thisArg).flat(1);
                    };
                  }
                  if (!Array.prototype.includes) {
                    Array.prototype.includes = function(value, fromIndex) {
                      var start = fromIndex || 0;
                      for (var i = start; i < this.length; i++) {
                        if (this[i] === value || (this[i] !== this[i] && value !== value)) return true;
                      }
                      return false;
                    };
                  }
                  if (!Array.prototype.find) {
                    Array.prototype.find = function(fn, thisArg) {
                      for (var i = 0; i < this.length; i++) {
                        if (fn.call(thisArg, this[i], i, this)) return this[i];
                      }
                      return undefined;
                    };
                  }
                  if (!Array.prototype.findIndex) {
                    Array.prototype.findIndex = function(fn, thisArg) {
                      for (var i = 0; i < this.length; i++) {
                        if (fn.call(thisArg, this[i], i, this)) return i;
                      }
                      return -1;
                    };
                  }
                  if (!Array.from) {
                    Array.from = function(iterable, mapFn, thisArg) {
                      if (iterable == null) {
                        throw new TypeError("Array.from requires an array-like object or iterable");
                      }
                      var arr = [];
                      var idx = 0;
                      if (typeof Symbol === "function" && Symbol.iterator && typeof iterable[Symbol.iterator] === "function") {
                        var iterator = iterable[Symbol.iterator]();
                        var step;
                        while (!(step = iterator.next()).done) {
                          arr.push(mapFn ? mapFn.call(thisArg, step.value, idx) : step.value);
                          idx++;
                        }
                        return arr;
                      }
                      if (typeof iterable.next === "function") {
                        var step2;
                        while (!(step2 = iterable.next()).done) {
                          arr.push(mapFn ? mapFn.call(thisArg, step2.value, idx) : step2.value);
                          idx++;
                        }
                        return arr;
                      }
                      if (iterable.length !== undefined) {
                        var len = Number(iterable.length) || 0;
                        for (var i = 0; i < len; i++) {
                          arr.push(mapFn ? mapFn.call(thisArg, iterable[i], i) : iterable[i]);
                        }
                        return arr;
                      }
                      if (typeof iterable.forEach === "function") {
                        iterable.forEach(function(value) {
                          arr.push(mapFn ? mapFn.call(thisArg, value, idx) : value);
                          idx++;
                        });
                        return arr;
                      }
                      return arr;
                    };
                  }
                  if (!Object.entries) {
                    Object.entries = function(obj) {
                      var entries = [];
                      for (var key in obj) {
                        if (Object.prototype.hasOwnProperty.call(obj, key)) {
                          entries.push([key, obj[key]]);
                        }
                      }
                      return entries;
                    };
                  }
                  if (!Object.values) {
                    Object.values = function(obj) {
                      var values = [];
                      for (var key in obj) {
                        if (Object.prototype.hasOwnProperty.call(obj, key)) {
                          values.push(obj[key]);
                        }
                      }
                      return values;
                    };
                  }
                  if (!Object.assign) {
                    Object.assign = function(target) {
                      for (var i = 1; i < arguments.length; i++) {
                        var source = arguments[i];
                        if (source != null) {
                          for (var key in source) {
                            if (Object.prototype.hasOwnProperty.call(source, key)) {
                              target[key] = source[key];
                            }
                          }
                        }
                      }
                      return target;
                    };
                  }
                  if (!String.prototype.includes) {
                    String.prototype.includes = function(search, start) {
                      return this.indexOf(search, start || 0) !== -1;
                    };
                  }
                  if (!String.prototype.startsWith) {
                    String.prototype.startsWith = function(search, pos) {
                      pos = pos || 0;
                      return this.substr(pos, search.length) === search;
                    };
                  }
                  if (!String.prototype.endsWith) {
                    String.prototype.endsWith = function(search, thisLen) {
                      if (thisLen === undefined) thisLen = this.length;
                      return this.substring(thisLen - search.length, thisLen) === search;
                    };
                  }
                  if (!String.prototype.trimStart) {
                    String.prototype.trimStart = function() { return this.replace(/^\s+/, ''); };
                  }
                  if (!String.prototype.trimEnd) {
                    String.prototype.trimEnd = function() { return this.replace(/\s+$/, ''); };
                  }
                  if (!String.prototype.padStart) {
                    String.prototype.padStart = function(len, fill) {
                      var s = String(this);
                      fill = fill || ' ';
                      while (s.length < len) s = fill + s;
                      return s.substring(s.length - len);
                    };
                  }
                  if (!String.prototype.padEnd) {
                    String.prototype.padEnd = function(len, fill) {
                      var s = String(this);
                      fill = fill || ' ';
                      while (s.length < len) s = s + fill;
                      return s.substring(0, len);
                    };
                  }
                  if (!String.prototype.replaceAll) {
                    String.prototype.replaceAll = function(search, replacement) {
                      return this.split(search).join(replacement);
                    };
                  }
                  if (!Number.isFinite) {
                    Number.isFinite = function(value) {
                      return typeof value === 'number' && isFinite(value);
                    };
                  }
                  if (!Number.isNaN) {
                    Number.isNaN = function(value) {
                      return typeof value === 'number' && value !== value;
                    };
                  }
                  if (typeof global.Intl === 'undefined') {
                    global.Intl = {};
                    global.Intl.DateTimeFormat = function(locale, options) {
                      return {
                        format: function(date) {
                          try { date = new Date(date); return date.toISOString().split('T')[0]; }
                          catch(e) { return String(date); }
                        },
                        resolvedOptions: function() { return {}; }
                      };
                    };
                    global.Intl.NumberFormat = function(locale, options) {
                      return {
                        format: function(n) { return String(n); },
                        resolvedOptions: function() { return {}; }
                      };
                    };
                    global.Intl.Collator = function(locale, options) {
                      return {
                        compare: function(a, b) {
                          a = String(a || ''); b = String(b || '');
                          return a < b ? -1 : a > b ? 1 : 0;
                        },
                        resolvedOptions: function() { return {}; }
                      };
                    };
                  }
                })(this);
            """.trimIndent(),
        ).joinToString("\n")
    }
}

class NovelJsModuleRegistry(
    private val assetLoader: ((String) -> String)? = null,
) {
    fun registerModules(runtime: QuickJs) {
        modules().forEach { module ->
            runtime.evaluate(module.script, module.name)
        }
    }

    fun modules(): List<NovelJsModule> {
        return listOf(
            NovelJsModule("novelStatus.js", novelStatusModule),
            NovelJsModule("storage.js", storageModule),
            NovelJsModule("filterInputs.js", filterInputsModule),
            NovelJsModule("defaultCover.js", defaultCoverModule),
            NovelJsModule("proseMirrorToHtml.js", proseMirrorToHtmlModule),
            NovelJsModule("fetch.js", fetchModule),
            NovelJsModule("isAbsoluteUrl.js", isAbsoluteUrlModule),
            NovelJsModule("pluginError.js", pluginErrorModule),
            NovelJsModule("typesConstants.js", typesConstantsModule),
            NovelJsModule("aes.js", aesModule),
            NovelJsModule("utils.js", utilsModule),
            NovelJsModule("urlencode.js", urlEncodeModule),
            NovelJsModule("cheerio.js", cheerioModule),
            NovelJsModule("htmlparser2.js", htmlParserModule()),
            NovelJsModule("dayjs.js", dayjsModule()),
        )
    }

    data class NovelJsModule(
        val name: String,
        val script: String,
    )

    private val novelStatusModule = """
        __defineModule("@libs/novelStatus", function(module, exports) {
          module.exports = {
            NovelStatus: {
              Unknown: "Unknown",
              Ongoing: "Ongoing",
              Completed: "Completed",
              Licensed: "Licensed",
              PublishingFinished: "Publishing Finished",
              Cancelled: "Cancelled",
              OnHiatus: "On Hiatus",
              STUB: "Stub",
              Inactive: "Inactive"
            }
          };
        });
    """.trimIndent()

    private val storageModule = """
        __defineModule("@libs/storage", function(module, exports) {
          function parseValue(raw) {
            if (!raw) return undefined;
            try { return JSON.parse(raw); } catch (e) { return { value: raw }; }
          }
          function parseStorageValue(raw) {
            if (!raw) return undefined;
            try { return JSON.parse(raw); } catch (e) { return raw; }
          }
          function stringifyValue(value) {
            if (typeof value === "string") return value;
            try { return JSON.stringify(value); } catch (e) { return String(value); }
          }
          function now() { return Date.now(); }
          function createStorage(getNative, setNative, removeNative, clearNative, keysNative) {
            function readRaw(key) {
              return getNative(String(key));
            }
            function readParsed(key) {
              return parseStorageValue(readRaw(key));
            }
            function readAll() {
              var result = {};
              var keys = JSON.parse(keysNative());
              for (var index = 0; index < keys.length; index++) {
                var key = keys[index];
                var value = readRaw(key);
                if (typeof value !== "undefined" && value !== null) {
                  result[key] = value;
                }
              }
              return result;
            }
            function keyAt(index) {
              var keys = JSON.parse(keysNative());
              return typeof keys[index] === "undefined" ? null : keys[index];
            }
            return {
              get: function(key, raw) {
                if (typeof key === "undefined") return readAll();
                return raw ? readRaw(key) : readParsed(key);
              },
              getItem: function(key) { return readParsed(key); },
              set: function(key, value) { setNative(String(key), stringifyValue(value)); },
              setItem: function(key, value) { setNative(String(key), stringifyValue(value)); },
              delete: function(key) { removeNative(String(key)); },
              remove: function(key) { removeNative(String(key)); },
              removeItem: function(key) { removeNative(String(key)); },
              clear: function() { clearNative(); },
              clearAll: function() { clearNative(); },
              getAllKeys: function() { return JSON.parse(keysNative()); },
              keys: function() { return JSON.parse(keysNative()); },
              key: function(index) { return keyAt(index); },
              get length() { return JSON.parse(keysNative()).length; }
            };
          }
          var storage = {
            set: function(key, value, expires) {
              var expiry = null;
              if (expires instanceof Date) expiry = expires.getTime();
              else if (typeof expires === "number") expiry = expires;
              var payload = JSON.stringify({ value: value, expires: expiry, created: now() });
              __native.storageSet(String(key), payload);
            },
            get: function(key, raw) {
              var parsed = parseValue(__native.storageGet(String(key)));
              if (!parsed) return undefined;
              if (parsed.expires && now() > parsed.expires) {
                __native.storageRemove(String(key));
                return undefined;
              }
              return raw ? parsed : parsed.value;
            },
            getAllKeys: function() { return JSON.parse(__native.storageKeys()); },
            delete: function(key) { __native.storageRemove(String(key)); },
            clearAll: function() { __native.storageClear(); }
          };
          var localStorage = createStorage(
            __native.localStorageGet,
            __native.localStorageSet,
            __native.localStorageRemove,
            __native.localStorageClear,
            __native.localStorageKeys
          );
          var sessionStorage = createStorage(
            __native.sessionStorageGet,
            __native.sessionStorageSet,
            __native.sessionStorageRemove,
            __native.sessionStorageClear,
            __native.sessionStorageKeys
          );
          module.exports = { storage: storage, localStorage: localStorage, sessionStorage: sessionStorage };
        });
    """.trimIndent()

    private val filterInputsModule = """
        __defineModule("@libs/filterInputs", function(module, exports) {
          module.exports = {
            FilterTypes: {
              TextInput: "Text",
              Picker: "Picker",
              CheckboxGroup: "Checkbox",
              Switch: "Switch",
              ExcludableCheckboxGroup: "XCheckbox"
            }
          };
        });
    """.trimIndent()

    private val defaultCoverModule = """
        __defineModule("@libs/defaultCover", function(module, exports) {
          module.exports = {
            defaultCover: "https://github.com/lnreader/lnreader-plugins/blob/master/public/static/coverNotAvailable.webp?raw=true"
          };
        });
    """.trimIndent()

    private val proseMirrorToHtmlModule = """
        __defineModule("@libs/proseMirrorToHtml", function(module, exports) {
          function normalizeType(type) {
            if (typeof type !== "string") return "";
            return type.toLowerCase().replace(/[_-\s]/g, "");
          }
          function escapeHtml(value) {
            return String(value == null ? "" : value)
              .replace(/&/g, "&amp;")
              .replace(/</g, "&lt;")
              .replace(/>/g, "&gt;");
          }
          function escapeAttribute(value) {
            return escapeHtml(value).replace(/"/g, "&quot;").replace(/'/g, "&#39;");
          }
          function normalizeImageUrls(value, fallback) {
            var urls = Array.isArray(value) ? value : (value ? [value] : []);
            urls = urls.filter(function(item) { return !!item; });
            if (!urls.length && fallback) {
              urls.push(fallback);
            }
            return urls;
          }
          function applyMarks(text, marks) {
            if (!Array.isArray(marks) || !marks.length) return text;
            var rendered = text;
            for (var i = 0; i < marks.length; i++) {
              var mark = marks[i] || {};
              var type = normalizeType(mark.type);
              if (type === "bold" || type === "strong") rendered = "<b>" + rendered + "</b>";
              else if (type === "italic" || type === "em") rendered = "<i>" + rendered + "</i>";
              else if (type === "underline") rendered = "<u>" + rendered + "</u>";
              else if (type === "strike" || type === "s") rendered = "<s>" + rendered + "</s>";
              else if (type === "code") rendered = "<code>" + rendered + "</code>";
              else if (type === "link") {
                var href = mark.attrs && typeof mark.attrs.href === "string" ? mark.attrs.href : "";
                if (href) {
                  rendered = "<a href=\"" + escapeAttribute(href) + "\">" + rendered + "</a>";
                }
              }
            }
            return rendered;
          }
          function renderNodes(nodes, options) {
            if (!Array.isArray(nodes)) return "";
            var html = "";
            for (var i = 0; i < nodes.length; i++) {
              html += renderNode(nodes[i], options);
            }
            return html;
          }
          function renderNode(node, options) {
            if (!node || typeof node !== "object") return "";
            var type = normalizeType(node.type);
            var children = renderNodes(node.content, options);
            if (type === "doc") return children;
            if (type === "paragraph") return "<p>" + (children || "<br>") + "</p>";
            if (type === "bulletlist") return "<ul>" + (children || "<br>") + "</ul>";
            if (type === "orderedlist") return "<ol>" + (children || "<br>") + "</ol>";
            if (type === "listitem") return "<li>" + (children || "<br>") + "</li>";
            if (type === "blockquote") return "<blockquote>" + (children || "<br>") + "</blockquote>";
            if (type === "hardbreak") return "<br>";
            if (type === "horizontalrule" || type === "delimiter") return "<hr>";
            if (type === "heading") {
              var levelRaw = Number(node.attrs && node.attrs.level);
              var level = levelRaw >= 1 && levelRaw <= 6 ? levelRaw : 2;
              return "<h" + level + ">" + (children || "<br>") + "</h" + level + ">";
            }
            if (type === "image") {
              var resolved;
              if (options && typeof options.resolveImageUrls === "function") {
                try {
                  resolved = options.resolveImageUrls(node);
                } catch (_error) {
                  resolved = undefined;
                }
              }
              var fallback = node.attrs && typeof node.attrs.src === "string" ? node.attrs.src : undefined;
              var urls = normalizeImageUrls(resolved, fallback);
              if (!urls.length) return "";
              var alt = node.attrs && typeof node.attrs.alt === "string"
                ? " alt=\"" + escapeAttribute(node.attrs.alt) + "\""
                : "";
              var imageHtml = "";
              for (var j = 0; j < urls.length; j++) {
                imageHtml += "<img src=\"" + escapeAttribute(urls[j]) + "\"" + alt + ">";
              }
              return imageHtml;
            }
            if (type === "text") {
              return applyMarks(escapeHtml(node.text), node.marks);
            }
            return children;
          }
          function proseMirrorToHtml(input, options) {
            if (Array.isArray(input)) {
              return renderNodes(input, options || {});
            }
            if (input && typeof input === "object" && Array.isArray(input.content)) {
              return renderNodes(input.content, options || {});
            }
            return "";
          }
          module.exports = { proseMirrorToHtml: proseMirrorToHtml };
        });
    """.trimIndent()

    private val fetchModule = """
        __defineModule("@libs/fetch", function(module, exports) {
          function decodeBase64ToArrayBuffer(base64) {
            if (!base64) return new ArrayBuffer(0);
            var chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
            var clean = String(base64).replace(/[^A-Za-z0-9+/=]/g, "");
            var padding = 0;
            if (clean.length >= 2 && clean.slice(clean.length - 2) === "==") padding = 2;
            else if (clean.length >= 1 && clean.slice(clean.length - 1) === "=") padding = 1;
            var outLength = Math.floor((clean.length * 3) / 4) - padding;
            if (outLength < 0) outLength = 0;
            var out = new Uint8Array(outLength);
            var outIndex = 0;
            for (var i = 0; i < clean.length; i += 4) {
              var c1 = chars.indexOf(clean.charAt(i));
              var c2 = chars.indexOf(clean.charAt(i + 1));
              var c3 = chars.indexOf(clean.charAt(i + 2));
              var c4 = chars.indexOf(clean.charAt(i + 3));
              if (c1 < 0 || c2 < 0) break;
              var triplet = (c1 << 18) | (c2 << 12) | ((c3 < 0 ? 0 : c3) << 6) | (c4 < 0 ? 0 : c4);
              if (outIndex < out.length) out[outIndex++] = (triplet >> 16) & 255;
              if (outIndex < out.length && clean.charAt(i + 2) !== "=") out[outIndex++] = (triplet >> 8) & 255;
              if (outIndex < out.length && clean.charAt(i + 3) !== "=") out[outIndex++] = triplet & 255;
            }
            return out.buffer;
          }
          function makeResponse(response) {
            var src = response.headers || {};
            var headers = {};
            for (var key in src) {
              if (Object.prototype.hasOwnProperty.call(src, key)) headers[key.toLowerCase()] = src[key];
            }
            headers.get = function(name) { return this[name] != null ? this[name] : this[String(name).toLowerCase()] || null; };
            headers.has = function(name) { return this[name] != null || String(name).toLowerCase() in this; };
            var cachedArrayBuffer = null;
            var resolvedUrl = response.url || response.__requestUrl || "";
            return {
              ok: response.status >= 200 && response.status < 300,
              status: response.status,
              url: resolvedUrl,
              headers: headers,
              text: function() { return Promise.resolve(response.body || ""); },
              json: function() { return Promise.resolve(response.body ? JSON.parse(response.body) : null); },
              arrayBuffer: function() {
                if (cachedArrayBuffer != null) return Promise.resolve(cachedArrayBuffer);
                var bodyBase64 = response.bodyBase64;
                if (!bodyBase64 && response.__requestUrl) {
                  bodyBase64 = __native.fetchBinary(response.__requestUrl, response.__requestOptionsPayload || null);
                }
                cachedArrayBuffer = decodeBase64ToArrayBuffer(bodyBase64 || "");
                return Promise.resolve(cachedArrayBuffer);
              }
            };
          }
          function normalizeHeaders(raw) {
            if (!raw) return {};
            var out = {};
            if (typeof raw.forEach === "function" && typeof raw.get === "function") {
              raw.forEach(function(v, k) { out[String(k)] = String(v); });
              return out;
            }
            if (Array.isArray(raw)) {
              for (var i = 0; i < raw.length; i++) {
                if (raw[i] && raw[i].length >= 2) out[String(raw[i][0])] = String(raw[i][1]);
              }
              return out;
            }
            if (typeof raw === "object") {
              for (var k in raw) {
                if (Object.prototype.hasOwnProperty.call(raw, k) && raw[k] != null) {
                  out[String(k)] = String(raw[k]);
                }
              }
            }
            return out;
          }
          function normalizeInit(init) {
            if (!init) return { method: "GET", headers: {}, bodyType: "none", body: null, useWebview: false };
            var bodyType = "none";
            var body = null;
            var formEntries = null;
            var referrer = null;
            var origin = null;
            if (init.body != null) {
              if (init.body && init.body.__formDataEntries) {
                bodyType = "form";
                formEntries = init.body.__formDataEntries;
              } else {
                bodyType = "text";
                body = String(init.body);
              }
            }
            if (init.referrer != null) referrer = init.referrer;
            else if (init.referer != null) referrer = init.referer;
            else if (init.Referer != null) referrer = init.Referer;
            else if (init.Referrer != null) referrer = init.Referrer;

            if (init.origin != null) origin = init.origin;
            else if (init.Origin != null) origin = init.Origin;

            var useWebview = false;
            if (init.useWebview !== undefined && init.useWebview !== null) {
              useWebview = Boolean(init.useWebview) && String(init.useWebview).toLowerCase() !== "false";
            } else if (init.useWebView !== undefined && init.useWebView !== null) {
              useWebview = Boolean(init.useWebView) && String(init.useWebView).toLowerCase() !== "false";
            }

            var timeoutVal = null;
            if (init.timeout != null && isFinite(Number(init.timeout)) && Number(init.timeout) > 0) {
              timeoutVal = Number(init.timeout);
            }

            return {
              method: init.method || "GET",
              headers: normalizeHeaders(init.headers),
              bodyType: bodyType,
              body: body,
              formEntries: formEntries,
              referrer: referrer == null ? null : String(referrer),
              origin: origin == null ? null : String(origin),
              textEncoding: init.textEncoding == null ? null : String(init.textEncoding),
              redirect: init.redirect == null ? null : String(init.redirect),
              timeout: timeoutVal,
              useWebview: useWebview
            };
          }
          function normalizeFetchInput(url, options) {
            var resolvedUrl = url;
            var resolvedOptions = options;
            if (url && typeof url === "object") {
              if (url.url != null) {
                resolvedUrl = url.url;
              } else if (url.href != null) {
                resolvedUrl = url.href;
              }
              if (!resolvedOptions) {
                var derivedOptions = {};
                var hasDerivedOptions = false;
                if (url.method != null) {
                  derivedOptions.method = url.method;
                  hasDerivedOptions = true;
                }
                if (url.headers != null) {
                  derivedOptions.headers = url.headers;
                  hasDerivedOptions = true;
                }
                if (url.body != null) {
                  derivedOptions.body = url.body;
                  hasDerivedOptions = true;
                }
                if (url.referrer != null) {
                  derivedOptions.referrer = url.referrer;
                  hasDerivedOptions = true;
                } else if (url.referer != null) {
                  derivedOptions.referer = url.referer;
                  hasDerivedOptions = true;
                }
                if (url.origin != null) {
                  derivedOptions.origin = url.origin;
                  hasDerivedOptions = true;
                }
                if (url.textEncoding != null) {
                  derivedOptions.textEncoding = url.textEncoding;
                  hasDerivedOptions = true;
                }
                if (url.redirect != null) {
                  derivedOptions.redirect = url.redirect;
                  hasDerivedOptions = true;
                }
                if (url.timeout != null) {
                  derivedOptions.timeout = url.timeout;
                  hasDerivedOptions = true;
                }
                if (url.useWebview !== undefined) {
                  derivedOptions.useWebview = url.useWebview;
                  hasDerivedOptions = true;
                } else if (url.useWebView !== undefined) {
                  derivedOptions.useWebview = url.useWebView;
                  hasDerivedOptions = true;
                }
                if (hasDerivedOptions) {
                  resolvedOptions = derivedOptions;
                }
              }
            }
            if (resolvedUrl == null && resolvedOptions && typeof resolvedOptions.url === "string") {
              resolvedUrl = resolvedOptions.url;
            }
            return { url: resolvedUrl, options: resolvedOptions };
          }
          function fetchApi(url, options) {
            var input = normalizeFetchInput(url, options);
            if (input.url == null) throw new Error("fetchApi requires a URL");
            var requestUrl = String(input.url);
            var payload = JSON.stringify(normalizeInit(input.options));
            var raw = __native.fetch(requestUrl, payload);
            var response = JSON.parse(raw);
            response.__requestUrl = requestUrl;
            response.__requestOptionsPayload = payload;
            if (response.status === 0) {
              throw new Error("Network request failed: " + (response.body || "unknown error"));
            }
            return Promise.resolve(makeResponse(response));
          }
          function fetchText(url, options, encoding) {
            var mergedOptions = {};
            if (options && typeof options === "object") {
              for (var key in options) {
                if (Object.prototype.hasOwnProperty.call(options, key)) mergedOptions[key] = options[key];
              }
            }
            if (encoding != null) {
              mergedOptions.textEncoding = String(encoding);
            }
            try {
              return fetchApi(url, mergedOptions)
                .then(function(res) {
                  if (!res.ok) {
                    throw new Error("HTTP " + res.status + " fetching " + url);
                  }
                  return res.text();
                });
            } catch (e) {
              return Promise.reject(e);
            }
          }
          function fetchFile(url, options) {
            return fetchApi(url, options).then(function(res) { return res.text(); });
          }
          function fetchProto(config, url, options) {
            var input = normalizeFetchInput(url, options);
            if (input.url == null) throw new Error("fetchProto requires a URL");
            var configPayload = JSON.stringify(config || {});
            var optionsPayload = input.options == null ? null : JSON.stringify(normalizeInit(input.options));
            var response = __native.fetchProto(String(input.url), configPayload, optionsPayload);
            return Promise.resolve(response ? JSON.parse(response) : null);
          }
          function fetchViaWebview(url, options) {
            var merged = {};
            if (options && typeof options === "object") {
              for (var k in options) {
                if (Object.prototype.hasOwnProperty.call(options, k)) merged[k] = options[k];
              }
            }
            merged.useWebview = true;
            return fetchApi(url, merged);
          }
          fetchApi.fetchApi = fetchApi;
          fetchApi.fetchText = fetchText;
          fetchApi.fetchProto = fetchProto;
          fetchApi.fetchFile = fetchFile;
          fetchApi.fetchViaWebview = fetchViaWebview;
          fetchApi.default = fetchApi;
          module.exports = fetchApi;
          exports.fetchApi = fetchApi;
          exports.fetchText = fetchText;
          exports.fetchProto = fetchProto;
          exports.fetchFile = fetchFile;
          exports.fetchViaWebview = fetchViaWebview;
          exports.default = fetchApi;
        });
    """.trimIndent()

    private val isAbsoluteUrlModule = """
        __defineModule("@libs/isAbsoluteUrl", function(module, exports) {
          function isUrlAbsolute(value) {
            if (value == null) return false;
            var url = String(value);
            if (url) {
              if (url.indexOf("//") === 0) { return true; }
              if (url.indexOf("://") === -1) { return false; }
              if (url.indexOf(".") === -1) { return false; }
              if (url.indexOf("/") === -1) { return false; }
              if (url.indexOf(":") > url.indexOf("/")) { return false; }
              if (url.indexOf("://") < url.indexOf(".")) { return true; }
            }
            return false;
          }
          module.exports = { isUrlAbsolute: isUrlAbsolute };
        });
    """.trimIndent()

    private val pluginErrorModule = """
        __defineModule("@libs/pluginError", function(module, exports) {
          function PluginError(message, options) {
            var opts = (options && typeof options === "object") ? options : {};
            var msg = message != null ? String(message) : (opts.message != null ? String(opts.message) : "PluginError");
            var err = new Error(msg);
            if (Object.setPrototypeOf) Object.setPrototypeOf(err, PluginError.prototype);
            err.name = "PluginError";
            err.message = msg;
            err.code = opts.code != null ? String(opts.code) : "UNKNOWN";
            err.status = opts.status !== undefined ? opts.status : null;
            err.url = opts.url !== undefined ? opts.url : null;
            err.details = opts.details !== undefined ? opts.details : null;
            if (opts.recoverable !== undefined) {
              err.recoverable = Boolean(opts.recoverable);
            } else {
              var st = typeof err.status === "number" ? err.status : -1;
              err.recoverable = (st === 429 || st === 408 || (st >= 500 && st < 600));
            }
            return err;
          }
          PluginError.prototype = Object.create(Error.prototype);
          PluginError.prototype.constructor = PluginError;
          PluginError.prototype.name = "PluginError";
          PluginError.Unknown = "UNKNOWN";
          PluginError.NetworkError = "NETWORK_ERROR";
          PluginError.Timeout = "TIMEOUT";
          PluginError.Cloudflare = "CLOUDFLARE";
          PluginError.Captcha = "CAPTCHA";
          PluginError.RateLimited = "RATE_LIMITED";
          PluginError.AuthRequired = "AUTH_REQUIRED";
          PluginError.NotFound = "NOT_FOUND";
          PluginError.NovelNotFound = "NOVEL_NOT_FOUND";
          PluginError.ChapterNotFound = "CHAPTER_NOT_FOUND";
          PluginError.InvalidResponse = "INVALID_RESPONSE";
          PluginError.EmptyContent = "EMPTY_CONTENT";
          PluginError.ParseError = "PARSE_ERROR";

          function createPluginError(codeOrMessage, options) {
            var opts = (options && typeof options === "object") ? Object.assign({}, options) : {};
            if (opts.code != null) {
              return new PluginError(codeOrMessage, opts);
            }
            if (typeof codeOrMessage === "string" && /^[A-Z][A-Z0-9_]+$/.test(codeOrMessage)) {
              opts.code = codeOrMessage;
              return new PluginError(opts.message || codeOrMessage, opts);
            }
            return new PluginError(codeOrMessage, opts);
          }

          function httpError(statusOrRes, codeOrMsg, msgOrUrl, extraUrl) {
            var status = null;
            var code = null;
            var message = null;
            var resolvedUrl = extraUrl != null ? extraUrl : null;
            var resolvedDetails = null;
            if (statusOrRes && typeof statusOrRes === "object") {
              if (statusOrRes.status !== undefined) status = statusOrRes.status;
              if (statusOrRes.url != null) resolvedUrl = statusOrRes.url;
              if (statusOrRes.details !== undefined) resolvedDetails = statusOrRes.details;
              if (statusOrRes.message != null) message = statusOrRes.message;
              if (statusOrRes.code != null) code = statusOrRes.code;
            } else if (typeof statusOrRes === "number") {
              status = statusOrRes;
            }
            if (typeof codeOrMsg === "string") {
              if (/^[A-Z][A-Z0-9_]+$/.test(codeOrMsg) && code == null) code = codeOrMsg;
              else if (message == null) message = codeOrMsg;
            }
            if (typeof msgOrUrl === "string") {
              if (/^https?:\/\//i.test(msgOrUrl) && resolvedUrl == null) resolvedUrl = msgOrUrl;
              else if (message == null) message = msgOrUrl;
            } else if (msgOrUrl && typeof msgOrUrl === "object") {
              if (msgOrUrl.url != null && resolvedUrl == null) resolvedUrl = msgOrUrl.url;
              if (msgOrUrl.message != null && message == null) message = msgOrUrl.message;
              if (msgOrUrl.code != null && code == null) code = msgOrUrl.code;
              if (msgOrUrl.details !== undefined && resolvedDetails == null) resolvedDetails = msgOrUrl.details;
            }
            var finalMsg = message != null ? String(message) : ("HTTP " + (status != null ? status : "error"));
            var finalCode = code || (status === 429 ? PluginError.RateLimited : (status != null ? ("HTTP_" + status) : "HTTP_ERROR"));
            return new PluginError(finalMsg, { code: finalCode, status: status, url: resolvedUrl, details: resolvedDetails });
          }

          function isChallengeHtml(html, headers) {
            if (!html || typeof html !== "string") return false;
            var lower = html.toLowerCase();
            if (
              lower.indexOf("just a moment...") !== -1 ||
              lower.indexOf("cf-browser-verification") !== -1 ||
              lower.indexOf("cf_chl_") !== -1 ||
              lower.indexOf("attention required! | cloudflare") !== -1 ||
              lower.indexOf("ddos-guard") !== -1 ||
              lower.indexOf("checking your browser before accessing") !== -1
            ) {
              return true;
            }
            if (headers && typeof headers === "object") {
              var mitigated = headers["cf-mitigated"] || headers["Cf-Mitigated"];
              if (mitigated && String(mitigated).toLowerCase().indexOf("challenge") !== -1) return true;
            }
            return false;
          }

          function assertNoChallenge(html, url, status) {
            if (isChallengeHtml(html)) {
              throw new PluginError("Anti-bot challenge detected", {
                code: "CHALLENGE",
                status: status !== undefined ? status : 403,
                url: url || null,
                recoverable: true
              });
            }
            return html;
          }

          function checkResponse(response, options) {
            var opts = (options && typeof options === "object") ? options : {};
            if (!response) {
              throw new PluginError("Empty HTTP response", { code: "EMPTY_RESPONSE", url: opts.url || null, recoverable: true });
            }
            if ((opts.search || opts.allowNotFound) && response.status === 404) {
              return response;
            }
            if (response.status === 404 && opts.notFoundCode) {
              throw createPluginError(opts.notFoundCode, { status: 404, message: opts.message, url: response.url || opts.url || null });
            }
            if (response.ok === false || (typeof response.status === "number" && response.status >= 400)) {
              throw httpError(response, opts.message || ("HTTP " + response.status), opts.url || response.url || null, opts.details);
            }
            return response;
          }

          function isPluginError(err) {
            return Boolean(err && (err instanceof PluginError || err.name === "PluginError"));
          }

          var exported = {
            PluginError: PluginError,
            createPluginError: createPluginError,
            httpError: httpError,
            checkResponse: checkResponse,
            isChallengeHtml: isChallengeHtml,
            assertNoChallenge: assertNoChallenge,
            isPluginError: isPluginError
          };
          exported.default = exported;
          module.exports = exported;
        });
    """.trimIndent()

    private val typesConstantsModule = """
        __defineModule("@/types/constants", function(module, exports) {
          var statusModule = require("@libs/novelStatus");
          var coverModule = require("@libs/defaultCover");
          var errorModule = require("@libs/pluginError");
          module.exports = {
            NovelStatus: statusModule.NovelStatus,
            defaultCover: coverModule.defaultCover,
            PluginError: errorModule.PluginError
          };
        });
    """.trimIndent()

    private val aesModule = """
        __defineModule("@libs/aes", function(module, exports) {
          function toB64(u8) {
            var binary = "";
            for (var i = 0; i < u8.length; i++) binary += String.fromCharCode(u8[i]);
            return btoa(binary);
          }
          function fromB64(b64) {
            var binary = atob(b64);
            var u8 = new Uint8Array(binary.length);
            for (var i = 0; i < binary.length; i++) u8[i] = binary.charCodeAt(i);
            return u8;
          }
          module.exports = {
            gcm: function(keyBytes, ivBytes) {
              return {
                decrypt: function(cipherBytes) {
                  var keyB64 = toB64(keyBytes);
                  var ivB64 = toB64(ivBytes);
                  var cipherB64 = toB64(cipherBytes);
                  var plainB64 = __native.aesGcmDecrypt(keyB64, ivB64, cipherB64);
                  if (!plainB64) throw new Error("AES-GCM decrypt failed");
                  return fromB64(plainB64);
                }
              };
            }
          };
        });
    """.trimIndent()

    private val utilsModule = """
        __defineModule("@libs/utils", function(module, exports) {
          function utf8ToBytes(input) {
            var text = String(input);
            var bytes = [];
            for (var i = 0; i < text.length; i++) {
              var code = text.codePointAt(i);
              if (code > 0xffff) i++;
              if (code < 0x80) {
                bytes.push(code);
              } else if (code < 0x800) {
                bytes.push(0xc0 | (code >> 6), 0x80 | (code & 63));
              } else if (code < 0x10000) {
                bytes.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 63), 0x80 | (code & 63));
              } else {
                bytes.push(
                  0xf0 | (code >> 18),
                  0x80 | ((code >> 12) & 63),
                  0x80 | ((code >> 6) & 63),
                  0x80 | (code & 63)
                );
              }
            }
            return new Uint8Array(bytes);
          }
          function bytesToUtf8(bytes) {
            var out = "";
            var i = 0;
            while (i < bytes.length) {
              var b = bytes[i++];
              var code;
              if (b < 0x80) {
                code = b;
              } else if ((b & 0xe0) === 0xc0) {
                code = ((b & 31) << 6) | (bytes[i++] & 63);
              } else if ((b & 0xf0) === 0xe0) {
                code = ((b & 15) << 12) | ((bytes[i++] & 63) << 6) | (bytes[i++] & 63);
              } else {
                code = ((b & 7) << 18) | ((bytes[i++] & 63) << 12) | ((bytes[i++] & 63) << 6) | (bytes[i++] & 63);
              }
              if (code > 0xffff) {
                code -= 0x10000;
                out += String.fromCharCode(0xd800 + (code >> 10), 0xdc00 + (code & 0x3ff));
              } else {
                out += String.fromCharCode(code);
              }
            }
            return out;
          }
          module.exports = { utf8ToBytes: utf8ToBytes, bytesToUtf8: bytesToUtf8 };
        });
    """.trimIndent()

    private val urlEncodeModule = """
        __defineModule("urlencode", function(module, exports) {
          function isUtf8(charset) {
            if (charset == null) return true;
            var normalized = String(charset).toLowerCase().replace(/[^a-z0-9]/g, "");
            return normalized === "" || normalized === "utf8";
          }
          function encode(value, charset) {
            if (isUtf8(charset)) return encodeURIComponent(String(value));
            return __native.urlEncode(String(value), String(charset));
          }
          function decode(value, charset) {
            if (isUtf8(charset)) return decodeURIComponent(String(value));
            return __native.urlDecode(String(value), String(charset));
          }
          module.exports = { encode: encode, decode: decode };
        });
    """.trimIndent()

    private fun dayjsModule(): String {
        val bundleJs = assetLoader?.invoke("js/dayjs.bundle.js")
        if (bundleJs != null) {
            // IIFE bundle sets var __dayjs = ...; wrap it in __defineModule
            return """
                $bundleJs
                __defineModule("dayjs", function(module, exports) {
                  var d = typeof __dayjs !== "undefined" ? __dayjs : {};
                  var dayjs = d.default || d;
                  dayjs.default = dayjs;
                  module.exports = dayjs;
                });
            """.trimIndent()
        }
        // Fallback stub when no asset loader is available (e.g. unit tests)
        return """
            __defineModule("dayjs", function(module, exports) {
              var PT_MONTHS = {
                janeiro: 0, jan: 0, fevereiro: 1, fev: 1, "março": 2, marco: 2, mar: 2,
                abril: 3, abr: 3, maio: 4, mai: 4, junho: 5, jun: 5,
                julho: 6, jul: 6, agosto: 7, ago: 7, setembro: 8, set: 8,
                outubro: 9, out: 9, novembro: 10, nov: 10, dezembro: 11, dez: 11
              };
              var MONTHS_FULL = ["January","February","March","April","May","June","July","August","September","October","November","December"];
              var MONTHS_SHORT = ["Jan","Feb","Mar","Apr","May","Jun","Jul","Aug","Sep","Oct","Nov","Dec"];
              function pad2(n) { return (n < 10 ? "0" : "") + n; }
              function unitKey(unit) {
                var raw = String(unit || "millisecond").trim();
                if (raw === "M") return "month";
                var u = raw.toLowerCase().replace(/s$/, "");
                if (u === "millisecond" || u === "ms") return "millisecond";
                if (u === "second" || u === "sec") return "second";
                if (u === "minute" || u === "min" || u === "m") return "minute";
                if (u === "hour" || u === "hr" || u === "h") return "hour";
                if (u === "day" || u === "d") return "day";
                if (u === "week" || u === "w") return "week";
                if (u === "month" || u === "mo") return "month";
                if (u === "year" || u === "yr" || u === "y") return "year";
                return "millisecond";
              }
              function unitToMs(unit) {
                var k = unitKey(unit);
                if (k === "second") return 1000;
                if (k === "minute") return 60000;
                if (k === "hour") return 3600000;
                if (k === "day") return 86400000;
                if (k === "week") return 604800000;
                if (k === "month") return 2592000000;
                if (k === "year") return 31536000000;
                return 1;
              }
              function parseDate(input) {
                if (input == null) return new Date();
                if (input instanceof Date) return new Date(input.getTime());
                if (typeof input === "number") return new Date(input);
                if (typeof input === "object" && typeof input.toDate === "function") return new Date(input.toDate().getTime());
                var s = String(input).trim();
                if (!s) return new Date(NaN);
                var br = s.match(/^(\d{1,2})\/(\d{1,2})\/(\d{4})(?:\s+(\d{1,2}):(\d{2})(?::(\d{2}))?)?$/);
                if (br) {
                  return new Date(Number(br[3]), Number(br[2]) - 1, Number(br[1]), Number(br[4] || 0), Number(br[5] || 0), Number(br[6] || 0));
                }
                var pt = s.toLowerCase().match(/^(\d{1,2})\s+de\s+([a-zç]+)\s+de\s+(\d{4})$/);
                if (pt && PT_MONTHS[pt[2]] !== undefined) {
                  return new Date(Number(pt[3]), PT_MONTHS[pt[2]], Number(pt[1]));
                }
                return new Date(s);
              }
              function shiftDate(d, amount, unit) {
                var n = Number(amount) || 0;
                var k = unitKey(unit);
                if (k === "month") {
                  var m = new Date(d.getTime());
                  m.setMonth(m.getMonth() + n);
                  return m;
                }
                if (k === "year") {
                  var y = new Date(d.getTime());
                  y.setFullYear(y.getFullYear() + n);
                  return y;
                }
                return new Date(d.getTime() + (n * unitToMs(k)));
              }
              function formatDate(d, fmt) {
                if (isNaN(d.getTime())) return "Invalid Date";
                if (!fmt) return d.toISOString();
                var year = d.getFullYear();
                var month = d.getMonth() + 1;
                var day = d.getDate();
                var hours = d.getHours();
                var hours12 = hours % 12 || 12;
                var mins = d.getMinutes();
                var secs = d.getSeconds();
                return String(fmt).replace(/YYYY|YY|MMMM|MMM|MM|M|DD|D|HH|H|hh|h|mm|m|ss|s|A|a/g, function(tok) {
                  switch (tok) {
                    case "YYYY": return String(year);
                    case "YY": return String(year).slice(-2);
                    case "MMMM": return MONTHS_FULL[month - 1];
                    case "MMM": return MONTHS_SHORT[month - 1];
                    case "MM": return pad2(month);
                    case "M": return String(month);
                    case "DD": return pad2(day);
                    case "D": return String(day);
                    case "HH": return pad2(hours);
                    case "H": return String(hours);
                    case "hh": return pad2(hours12);
                    case "h": return String(hours12);
                    case "mm": return pad2(mins);
                    case "m": return String(mins);
                    case "ss": return pad2(secs);
                    case "s": return String(secs);
                    case "A": return hours >= 12 ? "PM" : "AM";
                    case "a": return hours >= 12 ? "pm" : "am";
                    default: return tok;
                  }
                });
              }
              function dayjs(input) {
                var d = parseDate(input);
                var obj = {
                  format: function(fmt) {
                    try { return formatDate(d, fmt); } catch(e) { return String(input || ""); }
                  },
                  subtract: function(amount, unit) { return dayjs(shiftDate(d, -(Number(amount) || 0), unit)); },
                  add: function(amount, unit) { return dayjs(shiftDate(d, Number(amount) || 0, unit)); },
                  date: function(v) { if (v === undefined) return d.getDate(); var n = new Date(d.getTime()); n.setDate(Number(v)); return dayjs(n); },
                  month: function(v) { if (v === undefined) return d.getMonth(); var n = new Date(d.getTime()); n.setMonth(Number(v)); return dayjs(n); },
                  year: function(v) { if (v === undefined) return d.getFullYear(); var n = new Date(d.getTime()); n.setFullYear(Number(v)); return dayjs(n); },
                  day: function() { return d.getDay(); },
                  hour: function(v) { if (v === undefined) return d.getHours(); var n = new Date(d.getTime()); n.setHours(Number(v)); return dayjs(n); },
                  minute: function(v) { if (v === undefined) return d.getMinutes(); var n = new Date(d.getTime()); n.setMinutes(Number(v)); return dayjs(n); },
                  second: function(v) { if (v === undefined) return d.getSeconds(); var n = new Date(d.getTime()); n.setSeconds(Number(v)); return dayjs(n); },
                  millisecond: function(v) { if (v === undefined) return d.getMilliseconds(); var n = new Date(d.getTime()); n.setMilliseconds(Number(v)); return dayjs(n); },
                  isValid: function() { return !isNaN(d.getTime()); },
                  isBefore: function(other) { return d.getTime() < dayjs(other).valueOf(); },
                  isAfter: function(other) { return d.getTime() > dayjs(other).valueOf(); },
                  isSame: function(other) { return d.getTime() === dayjs(other).valueOf(); },
                  diff: function(other, unit) {
                    var delta = d.getTime() - dayjs(other).valueOf();
                    return unit ? Math.trunc(delta / unitToMs(unit)) : delta;
                  },
                  toISOString: function() { return d.toISOString(); },
                  toDate: function() { return new Date(d.getTime()); },
                  unix: function() { return Math.floor(d.getTime() / 1000); },
                  valueOf: function() { return d.getTime(); }
                };
                return obj;
              }
              dayjs.extend = function() { return dayjs; };
              dayjs.locale = function() { return "en"; };
              dayjs.unix = function(sec) { return dayjs((Number(sec) || 0) * 1000); };
              dayjs.default = dayjs;
              module.exports = dayjs;
              exports.default = dayjs;
            });
        """.trimIndent()
    }

    private fun htmlParserModule(): String {
        val bundleJs = assetLoader?.invoke("js/htmlparser2.bundle.js")
        if (bundleJs != null) {
            // IIFE bundle sets var __htmlparser2 = ...; wrap it in __defineModule
            return """
                $bundleJs
                __defineModule("htmlparser2", function(module, exports) {
                  var hp2 = typeof __htmlparser2 !== "undefined" ? __htmlparser2 : {};
                  var resolved = hp2.default || hp2;
                  var VOID_TAGS = {
                    area: true, base: true, basefont: true, br: true, col: true,
                    command: true, embed: true, frame: true, hr: true, img: true,
                    input: true, isindex: true, keygen: true, link: true, meta: true,
                    param: true, source: true, track: true, wbr: true
                  };
                  function fallbackIsVoid(name) {
                    return Boolean(name && VOID_TAGS[String(name).toLowerCase()]);
                  }
                  if (resolved && resolved.Parser) {
                    if (resolved.Parser.prototype && typeof resolved.Parser.prototype.isVoidElement !== "function") {
                      resolved.Parser.prototype.isVoidElement = fallbackIsVoid;
                    }
                    if (typeof resolved.Parser.isVoidElement !== "function") {
                      resolved.Parser.isVoidElement = fallbackIsVoid;
                    }
                  }
                  module.exports = resolved;
                });
            """.trimIndent()
        }
        // Fallback stub
        return """
            __defineModule("htmlparser2", function(module, exports) {
              var VOID_ELEMENTS = {
                area: true, base: true, br: true, col: true, embed: true,
                hr: true, img: true, input: true, link: true, meta: true,
                param: true, source: true, track: true, wbr: true
              };
              function isVoidElement(name) {
                return Boolean(name && VOID_ELEMENTS[String(name).toLowerCase()]);
              }
              function Parser(handler) {
                this._handler = handler || {};
                this._buffer = "";
                this._paused = false;
              }
              Parser.prototype.isVoidElement = isVoidElement;
              Parser.isVoidElement = isVoidElement;
              Parser.prototype.pause = function() {
                this._paused = true;
              };
              Parser.prototype.resume = function() {
                this._paused = false;
              };
              Parser.prototype.reset = function() {
                this._buffer = "";
                this._paused = false;
                if (this._handler && this._handler.onreset) this._handler.onreset();
              };
              Parser.prototype.write = function(chunk) {
                this._buffer += chunk || "";
              };
              Parser.prototype.parseComplete = function(data) {
                this.reset();
                this.end(data);
              };
              Parser.prototype.end = function(chunk) {
                if (chunk) this.write(chunk);
                var html = this._buffer;
                this._buffer = "";
                this._paused = false;
                if (!html) {
                  if (this._handler && this._handler.onend) this._handler.onend();
                  return;
                }
                var handler = this._handler;
                var regex = /<!--[\s\S]*?-->|<\/?[a-zA-Z0-9:-]+(?:\s[^>]*?)?>/g;
                var lastIndex = 0;
                var match;
                while ((match = regex.exec(html)) !== null) {
                  if (this._paused) return;
                  var index = match.index;
                  if (index > lastIndex) {
                    var text = html.slice(lastIndex, index);
                    if (handler.ontext) handler.ontext(text);
                    if (this._paused) return;
                  }
                  var token = match[0];
                  if (token.startsWith("<!--")) {
                    lastIndex = regex.lastIndex;
                    continue;
                  }
                  var isClose = token[1] === "/";
                  var tagContent = token.substring(isClose ? 2 : 1, token.length - 1).trim();
                  var parts = tagContent.split(/\s+/);
                  var tagName = parts[0] || "";
                  if (isClose) {
                    if (handler.onclosetag) handler.onclosetag(tagName);
                    if (this._paused) return;
                    lastIndex = regex.lastIndex;
                    continue;
                  }
                  var attrs = {};
                  var attrRegex = /([^\s=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?/g;
                  var attrMatch;
                  while ((attrMatch = attrRegex.exec(tagContent)) !== null) {
                    var attrName = attrMatch[1];
                    if (attrName === tagName) continue;
                    var attrValue = attrMatch[2] || attrMatch[3] || attrMatch[4] || "";
                    attrs[attrName] = attrValue;
                  }
                  if (handler.onopentag) handler.onopentag(tagName, attrs);
                  if (this._paused) return;
                  if (token.endsWith("/>") || isVoidElement(tagName)) {
                    if (handler.onclosetag) handler.onclosetag(tagName);
                    if (this._paused) return;
                  }
                  lastIndex = regex.lastIndex;
                }
                if (this._paused) return;
                if (lastIndex < html.length && handler.ontext) {
                  handler.ontext(html.slice(lastIndex));
                }
                if (!this._paused && handler.onend) {
                  handler.onend();
                }
              };
              module.exports = {
                Parser: Parser,
                isVoidElement: isVoidElement,
                Tokenizer: { isVoidElement: isVoidElement }
              };
            });
        """.trimIndent()
    }

    private val cheerioModule = """
        __defineModule("cheerio", function(module, exports) {
          function makeRawNode(h) {
            var isText = __native.domIsTextNode(h);
            var tagName = isText ? '' : __native.domTagName(h);
            // 'tag' for real elements, 'text' for text nodes,
            // 'comment' for comment/other nodes (empty tagName, not text)
            var type = isText ? 'text' : (tagName !== '' ? 'tag' : 'comment');
            var obj = {
              handle: h,
              type: type,
              tagName: tagName,
              name: tagName,
              attribs: isText ? {} : JSON.parse(__native.domAttrs(h))
            };
            if (isText) {
              obj.data = __native.domText(h);
            } else {
              Object.defineProperty(obj, "children", {
                get: function() {
                  var kidHandles = JSON.parse(__native.domContents(h));
                  var kids = [];
                  for (var k = 0; k < kidHandles.length; k++) {
                    kids.push(makeRawNode(kidHandles[k]));
                  }
                  return kids;
                },
                enumerable: true,
                configurable: true
              });
              Object.defineProperty(obj, "childNodes", {
                get: function() { return obj.children; },
                enumerable: false,
                configurable: true
              });
            }
            return obj;
          }

          function contentToHtml(content) {
            if (typeof content === "string") return content;
            if (content == null) return "";
            if (Array.isArray(content)) {
              var out = "";
              for (var i = 0; i < content.length; i++) out += contentToHtml(content[i]);
              return out;
            }
            if (typeof content === "object") {
              if (content._handles && content._handles.length) {
                var out2 = "";
                for (var j = 0; j < content._handles.length; j++) {
                  out2 += __native.domOuterHtml(content._handles[j]);
                }
                return out2;
              }
              if (typeof content.handle === "number") {
                return __native.domOuterHtml(content.handle);
              }
              if (typeof content.html === "function") {
                var h = content.html();
                return h == null ? "" : String(h);
              }
            }
            return String(content);
          }

          function wrapHandles(handles, _prev) {
            if (!handles || !handles.length) handles = [];
            var api = {
              length: handles.length,
              _handles: handles,
              _prev: _prev || [],
              get attribs() {
                return handles.length ? JSON.parse(__native.domAttrs(handles[0])) : {};
              },
              get tagName() {
                return handles.length ? __native.domTagName(handles[0]) : '';
              },
              toArray: function() {
                var arr = [];
                for (var i = 0; i < handles.length; i++) {
                  arr.push(makeRawNode(handles[i]));
                }
                return arr;
              },
              get: function(index) {
                if (index == null) return api.toArray();
                if (index < 0) index = handles.length + index;
                if (!handles[index] && handles[index] !== 0) return undefined;
                return makeRawNode(handles[index]);
              },
              first: function() { return wrapHandles(handles.length > 0 ? [handles[0]] : []); },
              last: function() { return wrapHandles(handles.length > 0 ? [handles[handles.length - 1]] : []); },
              eq: function(index) {
                if (index < 0) index = handles.length + index;
                return wrapHandles(handles[index] != null ? [handles[index]] : []);
              },
              slice: function(start, end) {
                return wrapHandles(handles.slice(start, end));
              },
              text: function() {
                var out = "";
                for (var i = 0; i < handles.length; i++) out += __native.domText(handles[i]);
                return out;
              },
              html: function() {
                if (!handles.length) return null;
                return __native.domHtml(handles[0]);
              },
              xml: function() {
                if (!handles.length) return null;
                return __native.domXml(handles[0]);
              },
              attr: function(name, value) {
                if (name && typeof name === "object") {
                  for (var i = 0; i < handles.length; i++) {
                    for (var k in name) {
                      if (!Object.prototype.hasOwnProperty.call(name, k)) continue;
                      var v = name[k];
                      if (v === null) __native.domRemoveAttr(handles[i], String(k));
                      else if (v !== undefined) __native.domSetAttr(handles[i], String(k), String(v));
                    }
                  }
                  return api;
                }
                if (!handles.length) return value === undefined ? undefined : api;
                if (value !== undefined) {
                  for (var i = 0; i < handles.length; i++) {
                    if (value === null) __native.domRemoveAttr(handles[i], String(name));
                    else __native.domSetAttr(handles[i], String(name), String(value));
                  }
                  return api;
                }
                var val = __native.domAttr(handles[0], String(name));
                return val == null ? undefined : val;
              },
              data: function(key) {
                if (!handles.length) return undefined;
                var val = __native.domData(handles[0], String(key));
                return val == null ? undefined : val;
              },
              val: function() {
                if (!handles.length) return undefined;
                return __native.domVal(handles[0]);
              },
              prop: function(name) {
                if (!handles.length) return undefined;
                if (name === "tagName" || name === "nodeName") return __native.domTagName(handles[0]);
                return api.attr(name);
              },
              hasClass: function(className) {
                if (!handles.length) return false;
                return __native.domHasClass(handles[0], String(className));
              },
              is: function(selector) {
                if (!handles.length) return false;
                return __native.domIs(handles[0], String(selector));
              },
              find: function(selector) {
                var s = String(selector);
                // Jsoup does not support relative CSS combinators like "> a".
                // Use children() which iterates direct child elements and
                // filters by tag/selector via Jsoup's Element.is().
                if (s.indexOf(">") === 0) {
                  var tag = s.replace(/^\s*>\s*/, "");
                  var result = [];
                  for (var i = 0; i < handles.length; i++) {
                    var kids = JSON.parse(__native.domChildren(handles[i], tag || ""));
                    for (var j = 0; j < kids.length; j++) result.push(kids[j]);
                  }
                  return wrapHandles(result, handles.slice());
                }
                var result = [];
                for (var i = 0; i < handles.length; i++) {
                  var found = JSON.parse(__native.domSelect(handles[i], s));
                  for (var j = 0; j < found.length; j++) result.push(found[j]);
                }
                return wrapHandles(result, handles.slice());
              },
              parent: function(selector) {
                var result = [];
                var seen = {};
                for (var i = 0; i < handles.length; i++) {
                  var p = __native.domParent(handles[i]);
                  if (p >= 0 && !seen[p]) {
                    if (!selector || __native.domIs(p, String(selector))) {
                      result.push(p);
                      seen[p] = true;
                    }
                  }
                }
                return wrapHandles(result, handles.slice());
              },
              parents: function(selector) {
                var result = [];
                var seen = {};
                for (var i = 0; i < handles.length; i++) {
                  var p = __native.domParent(handles[i]);
                  while (p >= 0) {
                    if (!seen[p]) {
                      if (!selector || __native.domIs(p, String(selector))) {
                        result.push(p);
                      }
                      seen[p] = true;
                    }
                    p = __native.domParent(p);
                  }
                }
                return wrapHandles(result, handles.slice());
              },
              children: function(selector) {
                var result = [];
                for (var i = 0; i < handles.length; i++) {
                  var kids = JSON.parse(__native.domChildren(handles[i], selector || null));
                  for (var j = 0; j < kids.length; j++) result.push(kids[j]);
                }
                return wrapHandles(result, handles.slice());
              },
              contents: function() {
                var result = [];
                for (var i = 0; i < handles.length; i++) {
                  var c = JSON.parse(__native.domContents(handles[i]));
                  for (var j = 0; j < c.length; j++) result.push(c[j]);
                }
                return wrapHandles(result, handles.slice());
              },
              next: function(selector) {
                var result = [];
                for (var i = 0; i < handles.length; i++) {
                  var n = __native.domNext(handles[i], selector || null);
                  if (n >= 0) result.push(n);
                }
                return wrapHandles(result, handles.slice());
              },
              nextAll: function(selector) {
                var result = [];
                for (var i = 0; i < handles.length; i++) {
                  var arr = JSON.parse(__native.domNextAll(handles[i], selector || null));
                  for (var j = 0; j < arr.length; j++) result.push(arr[j]);
                }
                return wrapHandles(result, handles.slice());
              },
              prev: function(selector) {
                var result = [];
                for (var i = 0; i < handles.length; i++) {
                  var p = __native.domPrev(handles[i], selector || null);
                  if (p >= 0) result.push(p);
                }
                return wrapHandles(result, handles.slice());
              },
              prevAll: function(selector) {
                var result = [];
                for (var i = 0; i < handles.length; i++) {
                  var arr = JSON.parse(__native.domPrevAll(handles[i], selector || null));
                  for (var j = 0; j < arr.length; j++) result.push(arr[j]);
                }
                return wrapHandles(result, handles.slice());
              },
              siblings: function(selector) {
                var result = [];
                for (var i = 0; i < handles.length; i++) {
                  var arr = JSON.parse(__native.domSiblings(handles[i], selector || null));
                  for (var j = 0; j < arr.length; j++) result.push(arr[j]);
                }
                return wrapHandles(result, handles.slice());
              },
              closest: function(selector) {
                var result = [];
                var seen = {};
                for (var i = 0; i < handles.length; i++) {
                  var c = __native.domClosest(handles[i], String(selector));
                  if (c >= 0 && !seen[c]) {
                    result.push(c);
                    seen[c] = true;
                  }
                }
                return wrapHandles(result, handles.slice());
              },
              has: function(selector) {
                var filtered = [];
                for (var i = 0; i < handles.length; i++) {
                  if (__native.domHas(handles[i], String(selector))) filtered.push(handles[i]);
                }
                return wrapHandles(filtered, handles.slice());
              },
              not: function(selector) {
                if (typeof selector === "function") {
                  var filtered = [];
                  for (var i = 0; i < handles.length; i++) {
                    var wrapped = wrapHandles([handles[i]]);
                    if (!selector.call(wrapped, i, wrapped)) {
                      filtered.push(handles[i]);
                    }
                  }
                  return wrapHandles(filtered, handles.slice());
                }
                var filtered2 = [];
                for (var i = 0; i < handles.length; i++) {
                  if (!__native.domIs(handles[i], String(selector))) filtered2.push(handles[i]);
                }
                return wrapHandles(filtered2, handles.slice());
              },
              filter: function(predicate) {
                if (typeof predicate === "function") {
                  var filtered = [];
                  for (var i = 0; i < handles.length; i++) {
                    var wrapped = wrapHandles([handles[i]]);
                    if (predicate.call(wrapped, i, wrapped)) {
                      filtered.push(handles[i]);
                    }
                  }
                  return wrapHandles(filtered, handles.slice());
                }
                if (typeof predicate === "string") {
                  var filtered2 = [];
                  for (var i = 0; i < handles.length; i++) {
                    if (__native.domIs(handles[i], predicate)) filtered2.push(handles[i]);
                  }
                  return wrapHandles(filtered2, handles.slice());
                }
                return api;
              },
              each: function(fn) {
                for (var i = 0; i < handles.length; i++) {
                  var wrapped = wrapHandles([handles[i]]);
                  var ret = fn.call(wrapped, i, wrapped);
                  if (ret === false) break;
                }
                return api;
              },
              map: function(fn) {
                var mapped = [];
                for (var i = 0; i < handles.length; i++) {
                  var wrapped = wrapHandles([handles[i]]);
                  mapped.push(fn.call(wrapped, i, wrapped));
                }
                return {
                  get: function(index) {
                    if (index == null) return mapped.slice();
                    return mapped[index];
                  },
                  toArray: function() { return mapped.slice(); }
                };
              },
              remove: function() {
                for (var i = 0; i < handles.length; i++) {
                  __native.domRemove(handles[i]);
                }
                handles = [];
                api.length = 0;
                return api;
              },
              replaceWith: function(content) {
                for (var i = 0; i < handles.length; i++) {
                  var resolved = typeof content === "function"
                    ? content.call(wrapHandles([handles[i]]), i, wrapHandles([handles[i]]))
                    : content;
                  __native.domReplaceWith(handles[i], contentToHtml(resolved));
                }
                return api;
              },
              before: function(content) {
                var newHtml = contentToHtml(content);
                for (var i = 0; i < handles.length; i++) {
                  __native.domBefore(handles[i], newHtml);
                }
                return api;
              },
              after: function(content) {
                var newHtml = contentToHtml(content);
                for (var i = 0; i < handles.length; i++) {
                  __native.domAfter(handles[i], newHtml);
                }
                return api;
              },
              append: function(content) {
                var newHtml = contentToHtml(content);
                for (var i = 0; i < handles.length; i++) {
                  __native.domAppend(handles[i], newHtml);
                }
                return api;
              },
              prepend: function(content) {
                var newHtml = contentToHtml(content);
                for (var i = 0; i < handles.length; i++) {
                  __native.domPrepend(handles[i], newHtml);
                }
                return api;
              },
              empty: function() {
                for (var i = 0; i < handles.length; i++) {
                  __native.domEmpty(handles[i]);
                }
                return api;
              },
              addClass: function(className) {
                for (var i = 0; i < handles.length; i++) {
                  __native.domAddClass(handles[i], String(className));
                }
                return api;
              },
              removeAttr: function(name) {
                for (var i = 0; i < handles.length; i++) {
                  __native.domRemoveAttr(handles[i], String(name));
                }
                return api;
              },
              removeClass: function(className) {
                for (var i = 0; i < handles.length; i++) {
                  __native.domRemoveClass(handles[i], String(className));
                }
                return api;
              },
              clone: function() {
                // Clone via outerHtml re-parse, unwrapping the synthetic html>body wrapper
                var result = [];
                for (var i = 0; i < handles.length; i++) {
                  var outer = __native.domOuterHtml(handles[i]);
                  var docH = __native.domLoad(outer);
                  var htmlKids = JSON.parse(__native.domChildren(docH, null));
                  var targetH = docH;
                  if (htmlKids.length === 1 && __native.domTagName(htmlKids[0]).toLowerCase() === "html") {
                    var bodies = JSON.parse(__native.domChildren(htmlKids[0], "body"));
                    if (bodies.length) targetH = bodies[0];
                  }
                  var kids = JSON.parse(__native.domContents(targetH));
                  for (var j = 0; j < kids.length; j++) result.push(kids[j]);
                }
                return wrapHandles(result);
              },
              index: function(el) {
                if (!arguments.length) {
                  // Index within parent
                  if (!handles.length) return -1;
                  var sibs = JSON.parse(__native.domSiblings(handles[0], null));
                  var p = __native.domParent(handles[0]);
                  if (p < 0) return -1;
                  var allKids = JSON.parse(__native.domChildren(p, null));
                  for (var i = 0; i < allKids.length; i++) {
                    if (allKids[i] === handles[0]) return i;
                  }
                  return -1;
                }
                return -1;
              },
              add: function(other) {
                var otherHandles = [];
                if (other && other._handles) otherHandles = other._handles;
                return wrapHandles(handles.concat(otherHandles));
              },
              end: function() {
                return _prev && _prev.length ? wrapHandles(_prev) : wrapHandles([]);
              },
              addBack: function() {
                return wrapHandles(handles.concat(_prev || []));
              },
              andSelf: function() {
                return wrapHandles(handles.concat(_prev || []));
              }
            };
            // Array-like index access (e.g., children()[0], siblings()[1])
            // Cheerio plugins expect [0] to return a DOM node with .attribs
            for (var i = 0; i < handles.length; i++) {
              (function(idx) {
                Object.defineProperty(api, String(idx), {
                  get: function() {
                    if (!handles[idx] && handles[idx] !== 0) return undefined;
                    return makeRawNode(handles[idx]);
                  },
                  enumerable: true,
                  configurable: true
                });
              })(i);
            }
            return api;
          }

          function load(html, opts) {
            var raw = String(html || "");
            var isXml = !!(opts && (opts.xmlMode || opts.xml));
            var rootHandle = __native.domLoad(isXml ? "\u0000__NOX_XML__\u0000" + raw : raw);
            function $(selector) {
              if (typeof selector === "string") {
                return wrapHandles(JSON.parse(__native.domSelect(rootHandle, selector)));
              }
              if (selector && typeof selector === "object" && selector._handles) {
                return selector;
              }
              if (typeof selector === "number") {
                return wrapHandles([selector]);
              }
              if (selector && typeof selector === "object" && typeof selector.handle === "number") {
                return wrapHandles([selector.handle]);
              }
              return wrapHandles([]);
            }
            $.text = function(selector) {
              if (typeof selector === "string") return $(selector).text();
              return __native.domText(rootHandle);
            };
            $.html = function(selector) {
              if (selector == null) return __native.domHtml(rootHandle);
              if (typeof selector === "string") return $(selector).html();
              // If given a wrapped cheerio object, return the outerHtml of its first element.
              // If given a raw node object (from toArray()), return its outerHtml.
              // This matches real cheerio's $.html(element) behaviour.
              if (selector && typeof selector === "object") {
                if (selector._handles && selector._handles.length) return __native.domOuterHtml(selector._handles[0]);
                if (typeof selector.handle === "number") return __native.domOuterHtml(selector.handle);
              }
              return __native.domHtml(rootHandle);
            };
            $.xml = function(selector) {
              if (selector == null) return __native.domXml(rootHandle);
              if (typeof selector === "string") return $(selector).xml();
              if (selector && typeof selector === "object") {
                if (selector._handles && selector._handles.length) return __native.domXml(selector._handles[0]);
                if (typeof selector.handle === "number") return __native.domXml(selector.handle);
              }
              return __native.domXml(rootHandle);
            };
            $.find = function(selector) { return $(selector); };
            $.root = function() { return wrapHandles([rootHandle]); };
            return $;
          }

          load.load = load;
          load.default = load;
          module.exports = load;
          exports.load = load;
          exports.default = load;
        });
    """.trimIndent()

    private fun stubModule(name: String): String {
        return """
            __defineModule("$name", function(module, exports) {
              module.exports = function() { throw new Error("$name module is not bundled"); };
            });
        """.trimIndent()
    }
}
