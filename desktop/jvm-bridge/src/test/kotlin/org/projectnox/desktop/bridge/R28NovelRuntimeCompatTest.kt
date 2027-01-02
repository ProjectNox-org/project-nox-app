package org.projectnox.desktop.bridge

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.Charset
import java.time.Instant
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class R28NovelRuntimeCompatTest {

    private lateinit var server: HttpServer
    private var port = 0
    private val win1252Hits = AtomicInteger(0)
    private val headHits = AtomicInteger(0)
    private val restHits = AtomicInteger(0)

    @BeforeAll
    fun setup() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port

        val win1252Charset = Charset.forName("windows-1252")
        val win1252Body = "<html><body><p>Ação \u201Ccoração\u201D \u2014 café!</p></body></html>".toByteArray(win1252Charset)

        server.createContext("/win1252") { ex ->
            win1252Hits.incrementAndGet()
            ex.responseHeaders.add("Content-Type", "text/html; charset=windows-1252")
            ex.sendResponseHeaders(200, win1252Body.size.toLong())
            ex.responseBody.use { it.write(win1252Body) }
        }

        val pngBytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2ZkAAAAASUVORK5CYII=",
        )
        server.createContext("/cover.png") { ex ->
            if (ex.requestMethod.equals("HEAD", ignoreCase = true)) {
                headHits.incrementAndGet()
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, -1)
                ex.close()
            } else {
                ex.responseHeaders.add("Content-Type", "image/png")
                ex.sendResponseHeaders(200, pngBytes.size.toLong())
                ex.responseBody.use { it.write(pngBytes) }
            }
        }

        server.createContext("/wp-json/wp/v2/posts") { ex ->
            restHits.incrementAndGet()
            val body = """
                [
                  {
                    "link": "http://127.0.0.1:$port/minha-novel/",
                    "title": { "rendered": "Minha Novel &amp; Drag&#245;es &#8211; Light Novel" },
                    "featured_media": 77,
                    "_embedded": {}
                  }
                ]
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.createContext("/wp-json/wp/v2/media") { ex ->
            val body = """
                [
                  {
                    "id": 77,
                    "source_url": "http://127.0.0.1:$port/cover.png"
                  }
                ]
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.executor = Executors.newCachedThreadPool()
        server.start()
    }

    @AfterAll
    fun teardown() {
        server.stop(0)
    }

    @Test
    fun `TextDecoder handles UTF-8, Windows-1252, UTF-16, ArrayBuffer, typed slice, and BOM`() {
        val utf8WithBom = Base64.getEncoder().encodeToString(
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Coração 日本語".toByteArray(Charsets.UTF_8),
        )
        val win1252B64 = Base64.getEncoder().encodeToString(
            "ção\u201C\u201D\u2014".toByteArray(Charset.forName("windows-1252")),
        )
        val utf16LeB64 = Base64.getEncoder().encodeToString("Olá".toByteArray(Charsets.UTF_16LE))
        val utf16BeB64 = Base64.getEncoder().encodeToString("Olá".toByteArray(Charsets.UTF_16BE))

        val res = NovelRuntime.evalPluginCall(
            script = """
                exports.default = {
                  run: function() {
                    var ab = __noxDecodeBase64ToArrayBuffer('$utf8WithBom');
                    var utf8 = new TextDecoder('utf-8').decode(ab);
                    var sliceView = new Uint8Array(ab, 3, 2); // first 2 bytes of "Coração" = "Co"
                    var sliced = new TextDecoder('utf-8').decode(sliceView);
                    var w1252 = new TextDecoder('windows-1252').decode(__noxDecodeBase64ToArrayBuffer('$win1252B64'));
                    var latin1 = new TextDecoder('iso-8859-1').decode(new Uint8Array([0xE9, 0xE7, 0xE3]));
                    var u16le = new TextDecoder('utf-16le').decode(__noxDecodeBase64ToArrayBuffer('$utf16LeB64'));
                    var u16be = new TextDecoder('utf-16be').decode(__noxDecodeBase64ToArrayBuffer('$utf16BeB64'));
                    return { utf8: utf8, sliced: sliced, w1252: w1252, latin1: latin1, u16le: u16le, u16be: u16be };
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-textdecoder.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
        )
        val v = res["value"]!!.jsonObject
        assertEquals("Coração 日本語", v["utf8"]!!.jsonPrimitive.content)
        assertEquals("Co", v["sliced"]!!.jsonPrimitive.content)
        assertEquals("ção\u201C\u201D\u2014", v["w1252"]!!.jsonPrimitive.content)
        assertEquals("éçã", v["latin1"]!!.jsonPrimitive.content)
        assertEquals("Olá", v["u16le"]!!.jsonPrimitive.content)
        assertEquals("Olá", v["u16be"]!!.jsonPrimitive.content)
    }

    @Test
    fun `fetch arrayBuffer performs a single HTTP request and preserves raw Windows-1252 bytes`() {
        win1252Hits.set(0)
        headHits.set(0)
        val res = NovelRuntime.evalPluginCall(
            script = """
                var fetchMod = require('@libs/fetch');
                exports.default = {
                  run: function() {
                    return fetchMod.fetchApi('http://127.0.0.1:$port/win1252').then(function(r) {
                      return r.arrayBuffer().then(function(ab1) {
                        return r.arrayBuffer().then(function(ab2) {
                          var txt1 = new TextDecoder('windows-1252').decode(ab1);
                          var txt2 = new TextDecoder('windows-1252').decode(ab2);
                          return fetchMod.fetchApi('http://127.0.0.1:$port/cover.png', { method: 'HEAD' }).then(function(hr) {
                            return {
                              sameLen: ab1.byteLength === ab2.byteLength,
                              ct: hr.headers.get('Content-Type'),
                              ctLower: hr.headers.get('content-type'),
                              okHead: hr.ok,
                              txt1: txt1,
                              txt2: txt2
                            };
                          });
                        });
                      });
                    });
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-fetch-ab.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
        )
        assertEquals(1, win1252Hits.get(), "fetch().arrayBuffer() must NOT issue a duplicate HTTP request")
        assertEquals(1, headHits.get())
        val v = res["value"]!!.jsonObject
        assertTrue(v["sameLen"]!!.jsonPrimitive.boolean)
        assertTrue(v["okHead"]!!.jsonPrimitive.boolean)
        assertEquals("image/png", v["ct"]!!.jsonPrimitive.content)
        assertEquals("image/png", v["ctLower"]!!.jsonPrimitive.content)
        assertTrue(v["txt1"]!!.jsonPrimitive.content.contains("Ação \u201Ccoração\u201D \u2014 café!"))
        assertEquals(v["txt1"]!!.jsonPrimitive.content, v["txt2"]!!.jsonPrimitive.content)
    }

    @Test
    fun `storage serializes objects arrays primitives as JSON and falls back on legacy raw strings`() {
        val pid = "r28-storage-test"
        NovelRuntime.storageClear(pid)
        NovelRuntime.storageSet(pid, "legacy", "plain-legacy-value")

        val res = NovelRuntime.evalPluginCall(
            script = """
                var storage = require('@libs/storage').storage;
                exports.default = {
                  run: function() {
                    storage.set('books', { a: 1, list: ['x', 'y'] });
                    storage.set('nums', [1, 2, 3]);
                    storage.set('count', 42);
                    storage.set('flag', false);
                    storage.set('name', 'Nox');
                    storage.set('temp', 'gone');
                    storage.set('temp', undefined);
                    return {
                      books: storage.get('books'),
                      nums: storage.get('nums'),
                      count: storage.get('count'),
                      flag: storage.get('flag'),
                      name: storage.get('name'),
                      tempType: typeof storage.get('temp'),
                      legacy: storage.get('legacy')
                    };
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-storage.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
            pluginId = pid,
        )
        val v = res["value"]!!.jsonObject
        assertEquals(1, v["books"]!!.jsonObject["a"]!!.jsonPrimitive.int)
        assertEquals("y", v["books"]!!.jsonObject["list"]!!.jsonArray[1].jsonPrimitive.content)
        assertEquals(3, v["nums"]!!.jsonArray.size)
        assertEquals(42, v["count"]!!.jsonPrimitive.int)
        assertFalse(v["flag"]!!.jsonPrimitive.boolean)
        assertEquals("Nox", v["name"]!!.jsonPrimitive.content)
        assertEquals("undefined", v["tempType"]!!.jsonPrimitive.content)
        assertEquals("plain-legacy-value", v["legacy"]!!.jsonPrimitive.content)
    }

    @Test
    fun `cheerio supports contents text nodes, children array, attr map, xmlMode, clone, replaceWith newlines, and safe dollar text`() {
        val res = NovelRuntime.evalPluginCall(
            script = """
                var cheerio = require('cheerio');
                exports.default = {
                  run: function() {
                    // dollar.text() with no arg and undefined selectors (animecenterbr)
                    var tDoc = cheerio.load('Titulo &amp; Dragões');
                    var rootText = tDoc.text();
                    var undefText = tDoc.text(undefined);
                    var emptySelLen = tDoc(undefined).length;
                    var emptySelLen2 = tDoc(null).length;

                    // .contents() includes text & comment nodes + .children array getter (centralnovel)
                    var cDoc = cheerio.load('<div id="s">Ola <b>mundo</b><!--c--> fim</div>');
                    var nodes = cDoc('#s').contents().toArray();
                    var types = nodes.map(function(n){ return n.type; });
                    var bChildren = nodes[1].children.map(function(n){ return n.data; });
                    var firstData = nodes[0].data;
                    var commentData = nodes[2].data;

                    // .clone() must NOT mutate original DOM (blnovels / drivedepobre)
                    var clDoc = cheerio.load('<div class="item">Cap 1 <span class="date">Ontem</span></div>');
                    var orig = clDoc('.item');
                    var copy = orig.clone();
                    copy.find('.date').remove();
                    var origAfter = orig.text().replace(/\s+/g, ' ').trim();
                    var copyAfter = copy.text().replace(/\s+/g, ' ').trim();

                    // .replaceWith("\n") preserves newline in .text() (blogdoamonnovels)
                    var nlDoc = cheerio.load('<div id="syn">Linha 1<br>Linha 2<br>Linha 3</div>');
                    var synText = nlDoc('#syn').find('br').replaceWith('\n').end().text().trim();

                    // xmlMode + .attr({...}) + .replaceWith(cheerioObj) (komga)
                    var xDoc = cheerio.load('<svg><image xlink:href="img/p1.png" width="800" height="600"/></svg>', { xmlMode: true });
                    xDoc('svg image').each(function(_, el) {
                      var imgEl = xDoc('<img />').attr({ src: new URL(xDoc(el).attr('xlink:href'), 'https://example.org/book/ch1/').href, width: xDoc(el).attr('width'), height: xDoc(el).attr('height') });
                      xDoc(el).closest('svg').replaceWith(imgEl);
                    });
                    var xmlOut = xDoc.html();

                    return {
                      rootText: rootText,
                      undefText: undefText,
                      emptySelLen: emptySelLen,
                      emptySelLen2: emptySelLen2,
                      types: types,
                      bChildren: bChildren,
                      firstData: firstData,
                      commentData: commentData,
                      origAfter: origAfter,
                      copyAfter: copyAfter,
                      synText: synText,
                      xmlOut: xmlOut
                    };
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-cheerio.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
        )
        val v = res["value"]!!.jsonObject
        assertEquals("Titulo & Dragões", v["rootText"]!!.jsonPrimitive.content)
        assertEquals("Titulo & Dragões", v["undefText"]!!.jsonPrimitive.content)
        assertEquals(0, v["emptySelLen"]!!.jsonPrimitive.int)
        assertEquals(0, v["emptySelLen2"]!!.jsonPrimitive.int)
        assertEquals(listOf("text", "tag", "comment", "text"), v["types"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("mundo"), v["bChildren"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("Ola ", v["firstData"]!!.jsonPrimitive.content)
        assertEquals("c", v["commentData"]!!.jsonPrimitive.content)
        assertEquals("Cap 1 Ontem", v["origAfter"]!!.jsonPrimitive.content)
        assertEquals("Cap 1", v["copyAfter"]!!.jsonPrimitive.content)
        assertEquals("Linha 1\nLinha 2\nLinha 3", v["synText"]!!.jsonPrimitive.content)
        val xmlOut = v["xmlOut"]!!.jsonPrimitive.content
        assertTrue(xmlOut.contains("src=\"https://example.org/book/ch1/img/p1.png\""), xmlOut)
        assertTrue(xmlOut.contains("width=\"800\""), xmlOut)
        assertFalse(xmlOut.contains("<svg"), xmlOut)
    }

    @Test
    fun `animecenterbr-style latestNovels resolves covers via Map, Array from, HEAD headers, and Promise all`() {
        headHits.set(0)
        restHits.set(0)
        val pluginFile = File.createTempFile("r28-animecenterbr-", ".js").apply {
            writeText(
                """
                var fetchMod = require('@libs/fetch');
                var cheerio = require('cheerio');
                exports.default = {
                  id: 'animecenterbr-sim',
                  name: 'Anime Center BR Sim',
                  site: 'http://127.0.0.1:$port',
                  version: '1.0.2',
                  popularNovels: function(page, opts) {
                    if (!opts || !opts.showLatestNovels) return Promise.resolve([]);
                    var self = this;
                    return fetchMod.fetchApi(self.site + '/wp-json/wp/v2/posts?page=' + page)
                      .then(function(r){ return r.json(); })
                      .then(function(posts) {
                        var byMedia = new Map();
                        var candidates = new Map();
                        for (var i = 0; i < posts.length; i++) {
                          var p = posts[i];
                          var path = new URL(p.link, self.site).pathname;
                          if (p.featured_media > 0) {
                            var arr = byMedia.get(p.featured_media) || [];
                            arr.push(path);
                            byMedia.set(p.featured_media, arr);
                          }
                        }
                        var ids = Array.from(byMedia.keys()).join(',');
                        return fetchMod.fetchApi(self.site + '/wp-json/wp/v2/media?include=' + ids)
                          .then(function(mr){ return mr.json(); })
                          .then(function(media) {
                            for (var j = 0; j < media.length; j++) {
                              var paths = byMedia.get(media[j].id) || [];
                              for (var k = 0; k < paths.length; k++) {
                                candidates.set(paths[k], media[j].source_url);
                              }
                            }
                            var covers = new Map();
                            var entries = Array.from(candidates.entries());
                            return Promise.all(entries.map(function(entry) {
                              var np = entry[0], cu = entry[1];
                              return fetchMod.fetchApi(cu, { method: 'HEAD' }).then(function(hr) {
                                var ct = hr.headers.get('content-type');
                                if (hr.ok && (!ct || /^image\//i.test(ct))) covers.set(np, cu);
                              });
                            })).then(function() {
                              return posts.map(function(p) {
                                var path = new URL(p.link, self.site).pathname;
                                var title = cheerio.load(p.title.rendered).text().replace(/\s+[–—-]\s+Light Novel.*$/i, '').trim();
                                return { name: title, path: path, cover: covers.get(path) };
                              });
                            });
                          });
                      });
                  }
                };
                """.trimIndent(),
            )
        }
        try {
            val res = NovelRuntime.latest(
                buildJsonObject {
                    put("jsPath", pluginFile.absolutePath)
                    put("page", 1)
                },
            )
            assertEquals("rhino-lnreader-js", res["runtime"]?.jsonPrimitive?.content)
            val novels = res["novels"]!!.jsonArray
            assertEquals(1, novels.size)
            assertTrue(res["hasNextPage"]!!.jsonPrimitive.boolean, "hasNextPage must be true when novels.isNotEmpty()")
            val first = novels[0].jsonObject
            assertEquals("Minha Novel & Dragões", first["title"]?.jsonPrimitive?.content)
            assertEquals("http://127.0.0.1:$port/cover.png", first["thumbnailUrl"]?.jsonPrimitive?.content)
            assertEquals(1, restHits.get())
            assertEquals(1, headHits.get())
        } finally {
            pluginFile.delete()
        }
    }

    @Test
    fun `dayjs supports seconds, milliseconds, unpadded YYYY-M-D, and PT-BR month names`() {
        val res = NovelRuntime.evalPluginCall(
            script = """
                var dayjs = require('dayjs');
                exports.default = {
                  run: function() {
                    var base = dayjs('2025-05-10T12:00:30Z');
                    var minus30s = base.subtract(30, 'second').toISOString();
                    var minus5s = base.subtract(5, 'seconds').toISOString();
                    var minus2s = base.subtract(2, 's').toISOString();
                    var minus500ms = base.subtract(500, 'ms').valueOf();
                    var minus10m = base.subtract(10, 'minute').format('HH:mm:ss');
                    var minus2h = base.subtract(2, 'hour').format('HH:mm:ss');
                    var unpadded = dayjs('2024-3-7').format('YYYY-MM-DD');
                    var pt1 = dayjs('5 de mar de 2024').format('YYYY-MM-DD');
                    var pt2 = dayjs('15 de fevereiro de 2025').format('YYYY-MM-DD');
                    var pt3 = dayjs('20 out 2023').format('YYYY-MM-DD');
                    return {
                      diff30s: base.valueOf() - dayjs(minus30s).valueOf(),
                      diff5s: base.valueOf() - dayjs(minus5s).valueOf(),
                      diff2s: base.valueOf() - dayjs(minus2s).valueOf(),
                      diff500ms: base.valueOf() - minus500ms,
                      minus10m: minus10m,
                      minus2h: minus2h,
                      unpadded: unpadded,
                      pt1: pt1,
                      pt2: pt2,
                      pt3: pt3
                    };
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-dayjs.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
        )
        val v = res["value"]!!.jsonObject
        assertEquals(30_000L, v["diff30s"]!!.jsonPrimitive.long)
        assertEquals(5_000L, v["diff5s"]!!.jsonPrimitive.long)
        assertEquals(2_000L, v["diff2s"]!!.jsonPrimitive.long)
        assertEquals(500L, v["diff500ms"]!!.jsonPrimitive.long)
        assertEquals("11:50:30", v["minus10m"]!!.jsonPrimitive.content)
        assertEquals("10:00:30", v["minus2h"]!!.jsonPrimitive.content)
        assertEquals("2024-03-07", v["unpadded"]!!.jsonPrimitive.content)
        assertEquals("2024-03-05", v["pt1"]!!.jsonPrimitive.content)
        assertEquals("2025-02-15", v["pt2"]!!.jsonPrimitive.content)
        assertEquals("2023-10-20", v["pt3"]!!.jsonPrimitive.content)
    }

    @Test
    fun `htmlparser2 preserves head metadata and fragment structure`() {
        val res = NovelRuntime.evalPluginCall(
            script = """
                var hp2 = require('htmlparser2');
                exports.default = {
                  run: function() {
                    var fullTags = [];
                    var metaContent = '';
                    var p1 = new hp2.Parser({
                      onopentag: function(name, attribs) {
                        fullTags.push(name);
                        if (name === 'meta' && attribs.property === 'og:title') metaContent = attribs.content;
                      }
                    }, { decodeEntities: true });
                    p1.write('<!doctype html><html><head><title>T</title><meta property="og:title" content="Oi"></head><body><p>Body</p></body></html>');
                    p1.end();

                    var fragTags = [];
                    var p2 = new hp2.Parser({
                      onopentag: function(name) { fragTags.push(name); }
                    });
                    p2.end('<meta name="k" content="v"><div>Hello</div>');
                    return { fullTags: fullTags, metaContent: metaContent, fragTags: fragTags };
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-hp2.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
        )
        val v = res["value"]!!.jsonObject
        val fullTags = v["fullTags"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(fullTags.contains("head"))
        assertTrue(fullTags.contains("title"))
        assertTrue(fullTags.contains("meta"))
        assertTrue(fullTags.contains("body"))
        assertTrue(fullTags.contains("p"))
        assertEquals("Oi", v["metaContent"]!!.jsonPrimitive.content)
        val fragTags = v["fragTags"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("meta", "div"), fragTags)
    }

    @Test
    fun `URL resolves RFC 3986 relative, parent, query, fragment, and protocol-relative references`() {
        val res = NovelRuntime.evalPluginCall(
            script = """
                exports.default = {
                  run: function() {
                    return {
                      parent: new URL('../x', 'https://example.org/a/b/c.html').href,
                      current: new URL('./y.png', 'https://example.org/a/b/c.html').href,
                      query: new URL('?page=2', 'https://example.org/novels/list').href,
                      hash: new URL('#cap-1', 'https://example.org/novels/list?page=2').href,
                      proto: new URL('//cdn.example.org/img.webp', 'https://example.org/').href,
                      rootRel: new URL('/cap/1', 'https://example.org/novel/abc/').href
                    };
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-url.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
        )
        val v = res["value"]!!.jsonObject
        assertEquals("https://example.org/a/x", v["parent"]!!.jsonPrimitive.content)
        assertEquals("https://example.org/a/b/y.png", v["current"]!!.jsonPrimitive.content)
        assertEquals("https://example.org/novels/list?page=2", v["query"]!!.jsonPrimitive.content)
        assertEquals("https://example.org/novels/list?page=2#cap-1", v["hash"]!!.jsonPrimitive.content)
        assertEquals("https://cdn.example.org/img.webp", v["proto"]!!.jsonPrimitive.content)
        assertEquals("https://example.org/cap/1", v["rootRel"]!!.jsonPrimitive.content)
    }

    @Test
    fun `htmlToReadableText extracts divs with br, avoids nested dupes, emits IMG markers, and strips scripts and handlers`() {
        val html = """
            <script>alert('xss')</script>
            <style>.x{color:red}</style>
            <nav><a href="/home">Menu</a></nav>
            <div class="adsbygoogle">Propaganda</div>
            <div>
              &mdash; Ol&aacute;, &ldquo;mundo&rdquo;!<br>
              Segunda linha com <b>negrito</b> e <i>it&aacute;lico</i> e <span class="w">texto</span>.<br><br>
              Terceira linha<sup><a href="#fn1">1</a></sup> com <a href="javascript:alert(1)">link ruim</a>.
            </div>
            <blockquote><p>Cita&ccedil;&atilde;o &uacute;nica</p></blockquote>
            <ul>
              <li><p>Item um</p></li>
              <li><p>Item dois</p></li>
            </ul>
            <hr>
            <figure>
              <img src="data:image/svg+xml;base64,PHN2Zz4=" data-lazy-src="../imagens/cena1.jpg" onerror="alert(2)">
              <figcaption>Legenda da cena</figcaption>
            </figure>
            <img width="1" height="1" src="https://tracker.example/pixel.gif">
            <button>Pr&oacute;ximo</button>
        """.trimIndent()

        val text = NovelRuntime.htmlToReadableText(html, "https://example.org/novel/cap-1/")
        assertTrue(text.contains("\u2014 Olá, \u201Cmundo\u201D!"), text)
        assertTrue(text.contains("Segunda linha com <b>negrito</b> e <i>itálico</i> e texto."), text)
        assertTrue(text.contains("Terceira linha<sup><a href=\"#fn1\">1</a></sup> com link ruim."), text)
        assertTrue(text.contains("• Item um"), text)
        assertTrue(text.contains("• Item dois"), text)
        assertTrue(text.contains("───"), text)
        assertTrue(text.contains("[[IMG:https://example.org/novel/imagens/cena1.jpg]]"), text)
        assertTrue(text.contains("Legenda da cena"), text)

        // Exact-once emission: no nested blockquote > p or li > p duplication
        assertEquals(1, Regex("Citação única").findAll(text).count(), text)
        assertEquals(1, Regex("Item um").findAll(text).count(), text)
        assertEquals(1, Regex("Item dois").findAll(text).count(), text)

        // Stripped noise & unsafe constructs
        assertFalse(text.contains("alert("), text)
        assertFalse(text.contains("onerror"), text)
        assertFalse(text.contains("javascript:"), text)
        assertFalse(text.contains("Propaganda"), text)
        assertFalse(text.contains("Menu"), text)
        assertFalse(text.contains("Próximo"), text)
        assertFalse(text.contains("tracker.example"), text)
        assertFalse(text.contains("<div"), text)
        assertFalse(text.contains("<span"), text)
    }

    @Test
    fun `details emits artist, PT-BR status, genres array, releaseTime, non-positional chapterNumber, and preserves duplicate titles`() {
        val pluginFile = File.createTempFile("r28-details-", ".js").apply {
            writeText(
                """
                exports.default = {
                  id: 'r28-details-sim',
                  name: 'Details Sim',
                  site: 'https://example.org',
                  version: '1.0.0',
                  parseNovel: function(path) {
                    return {
                      name: 'Crônicas',
                      cover: '/capa.jpg',
                      author: 'Autor A',
                      artist: 'Artista B',
                      status: 'Em andamento',
                      genres: ['Fantasia', 'Ação'],
                      summary: 'Resumo',
                      chapters: [
                        { name: 'Prólogo', path: '/cap/prologo', releaseTime: '15 de fevereiro de 2025' },
                        { name: 'Extra', path: '/cap/extra-1', chapterNumber: 1.5, releaseTime: '2025-03-01T10:00:00Z' },
                        { name: 'Extra', path: '/cap/extra-2', releaseTime: '1700000000' }
                      ]
                    };
                  }
                };
                """.trimIndent(),
            )
        }
        try {
            val det = NovelRuntime.details(
                buildJsonObject {
                    put("jsPath", pluginFile.absolutePath)
                    put("url", "https://example.org/novel/cronicas")
                },
            )
            assertEquals("rhino-lnreader-js", det["runtime"]?.jsonPrimitive?.content)
            assertEquals("Autor A", det["author"]?.jsonPrimitive?.content)
            assertEquals("Artista B", det["artist"]?.jsonPrimitive?.content)
            assertEquals(1, det["status"]?.jsonPrimitive?.int)
            assertEquals("Fantasia, Ação", det["genre"]?.jsonPrimitive?.content)

            val chapters = det["chapters"]!!.jsonArray
            assertEquals(3, chapters.size)

            val c0 = chapters[0].jsonObject
            assertEquals(-1.0, c0["chapterNumber"]!!.jsonPrimitive.double)
            assertEquals(Instant.parse("2025-02-15T00:00:00Z").toEpochMilli(), c0["dateUpload"]!!.jsonPrimitive.long)

            val c1 = chapters[1].jsonObject
            assertEquals(1.5, c1["chapterNumber"]!!.jsonPrimitive.double)
            assertEquals(Instant.parse("2025-03-01T10:00:00Z").toEpochMilli(), c1["dateUpload"]!!.jsonPrimitive.long)

            val c2 = chapters[2].jsonObject
            assertEquals("Extra", c2["name"]!!.jsonPrimitive.content)
            assertEquals("/cap/extra-2", c2["path"]!!.jsonPrimitive.content)
            assertEquals(-1.0, c2["chapterNumber"]!!.jsonPrimitive.double)
            assertEquals(1_700_000_000_000L, c2["dateUpload"]!!.jsonPrimitive.long)
        } finally {
            pluginFile.delete()
        }
    }

    @Test
    fun `chapterContent accepts short and image-only chapters and rejects anti-bot challenge HTML`() {
        val pluginFile = File.createTempFile("r28-chapter-", ".js").apply {
            writeText(
                """
                exports.default = {
                  id: 'r28-chapter-sim',
                  name: 'Chapter Sim',
                  site: 'https://example.org',
                  version: '1.0.0',
                  parseChapter: function(path) {
                    if (path === '/short') return '<p>Fim.</p>';
                    if (path === '/img') return '<img src="../ilust/01.jpg">';
                    if (path === '/dialogue') return '<p>Just a moment! Wait for me before leaving the tavern.</p>';
                    if (path === '/challenge') return '<html><head><title>Just a moment...</title></head><body><div class="cf-turnstile"></div></body></html>';
                    return '';
                  }
                };
                """.trimIndent(),
            )
        }
        try {
            val shortRes = NovelRuntime.chapterContent(
                buildJsonObject {
                    put("jsPath", pluginFile.absolutePath)
                    put("url", "https://example.org/short")
                },
            )
            assertEquals("rhino-lnreader-js", shortRes["runtime"]?.jsonPrimitive?.content)
            assertEquals("Fim.", shortRes["text"]?.jsonPrimitive?.content)

            val imgRes = NovelRuntime.chapterContent(
                buildJsonObject {
                    put("jsPath", pluginFile.absolutePath)
                    put("url", "https://example.org/img")
                },
            )
            assertEquals("rhino-lnreader-js", imgRes["runtime"]?.jsonPrimitive?.content)
            assertEquals("[[IMG:https://example.org/ilust/01.jpg]]", imgRes["text"]?.jsonPrimitive?.content)

            val dialogueRes = NovelRuntime.chapterContent(
                buildJsonObject {
                    put("jsPath", pluginFile.absolutePath)
                    put("url", "https://example.org/dialogue")
                },
            )
            assertEquals("rhino-lnreader-js", dialogueRes["runtime"]?.jsonPrimitive?.content)
            assertTrue(dialogueRes["text"]!!.jsonPrimitive.content.contains("Just a moment!"))

            assertThrows(IllegalStateException::class.java) {
                NovelRuntime.chapterContent(
                    buildJsonObject {
                        put("jsPath", pluginFile.absolutePath)
                        put("url", "https://example.org/challenge")
                    },
                )
            }
        } finally {
            pluginFile.delete()
        }
    }

    @Test
    fun `Rhino sandbox blocks arbitrary Java classes while keeping host bridge working`() {
        val res = NovelRuntime.evalPluginCall(
            script = """
                exports.default = {
                  run: function() {
                    var blocked = {};
                    function tryExec(name, fn) {
                      try { fn(); blocked[name] = false; } catch (_e) { blocked[name] = true; }
                    }
                    tryExec('runtime', function(){ return java.lang.Runtime.getRuntime(); });
                    tryExec('processBuilder', function(){ return new java.lang.ProcessBuilder('id'); });
                    tryExec('file', function(){ return new java.io.File('/'); });
                    tryExec('packages', function(){ return Packages.java.lang.System.getenv('PATH'); });
                    tryExec('getClass', function(){ return getClass(); });
                    var b64 = btoa('nox');
                    return { blocked: blocked, b64: b64, decoded: atob(b64) };
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-sandbox.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
        )
        val v = res["value"]!!.jsonObject
        val blocked = v["blocked"]!!.jsonObject
        assertTrue(blocked["runtime"]!!.jsonPrimitive.boolean)
        assertTrue(blocked["processBuilder"]!!.jsonPrimitive.boolean)
        assertTrue(blocked["file"]!!.jsonPrimitive.boolean)
        assertTrue(blocked["packages"]!!.jsonPrimitive.boolean)
        assertTrue(blocked["getClass"]!!.jsonPrimitive.boolean)
        assertEquals("bm94", v["b64"]!!.jsonPrimitive.content)
        assertEquals("nox", v["decoded"]!!.jsonPrimitive.content)
    }

    @Test
    fun `compiled script cache invalidates when plugin file changes on disk`() {
        val pluginFile = File.createTempFile("r28-cache-", ".js")
        try {
            pluginFile.writeText(
                """
                exports.default = {
                  id: 'r28-cache', name: 'Cache Test', site: 'https://example.org', version: '1.0.0',
                  popularNovels: function() { return [{ name: 'Versao 1', path: '/v1' }]; }
                };
                """.trimIndent(),
            )
            val r1 = NovelRuntime.popular(buildJsonObject { put("jsPath", pluginFile.absolutePath); put("page", 1) })
            assertEquals("Versao 1", r1["novels"]!!.jsonArray[0].jsonObject["title"]!!.jsonPrimitive.content)
            assertTrue(r1["hasNextPage"]!!.jsonPrimitive.boolean)

            pluginFile.writeText(
                """
                exports.default = {
                  id: 'r28-cache', name: 'Cache Test', site: 'https://example.org', version: '2.0.0',
                  popularNovels: function() { return [{ name: 'Versao 2 atualizada', path: '/v2' }]; }
                };
                """.trimIndent(),
            )
            pluginFile.setLastModified(System.currentTimeMillis() + 2_000L)
            val r2 = NovelRuntime.popular(buildJsonObject { put("jsPath", pluginFile.absolutePath); put("page", 1) })
            assertEquals("Versao 2 atualizada", r2["novels"]!!.jsonArray[0].jsonObject["title"]!!.jsonPrimitive.content)
        } finally {
            pluginFile.delete()
        }
    }

    @Test
    fun `rejects non-js catalog URLs and gzip payloads instead of compiling binary bytes`() {
        val pbErr = assertThrows(IllegalStateException::class.java) {
            NovelRuntime.popular(
                buildJsonObject {
                    put("jsPath", "/ext/nonexistent_r28_plugin.js")
                    put("pluginUrl", "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/index.pb")
                    put("page", 1)
                },
            )
        }
        assertTrue(pbErr.message!!.contains("inacessível no sandbox"))

        val jsonErr = assertThrows(IllegalStateException::class.java) {
            NovelRuntime.popular(
                buildJsonObject {
                    put("pluginUrl", "https://example.org/plugins.min.json?v=1#frag")
                    put("page", 1)
                },
            )
        }
        assertTrue(jsonErr.message!!.contains("índice de catálogo"))

        val gzFile = File.createTempFile("r28-gzip-", ".js")
        try {
            gzFile.writeBytes(byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00, 0x00, 0x00, 0x00, 0x00))
            val gzErr = assertThrows(IllegalStateException::class.java) {
                NovelRuntime.popular(buildJsonObject { put("jsPath", gzFile.absolutePath); put("page", 1) })
            }
            assertTrue(gzErr.message!!.contains("binário/compactado"))
        } finally {
            gzFile.delete()
        }
    }

    @Test
    fun `R28-17 htmlToReadableText escapes TextNode XSS while preserving plain ampersands and safe anchors`() {
        val xssPlain = NovelRuntime.htmlToReadableText(
            """<p>&lt;a href="#x" autofocus onfocus="alert(1)"&gt;x&lt;/a&gt;</p>""",
        )
        assertFalse(xssPlain.contains("<a "), "Escaped anchor markup must NOT become active <a tag: $xssPlain")
        assertTrue(xssPlain.startsWith("<span>") && xssPlain.endsWith("</span>"), "Expected safe span wrapper: $xssPlain")
        assertTrue(xssPlain.contains("&lt;a href="), "Expected escaped literal text: $xssPlain")

        val plainAmp = NovelRuntime.htmlToReadableText("<p>A &amp; B</p>")
        assertEquals("A & B", plainAmp)

        val mixed = NovelRuntime.htmlToReadableText("<p><b>Negrito</b> &amp; &lt;i&gt;literal&lt;/i&gt;</p>")
        assertEquals("<b>Negrito</b> &amp; &lt;i&gt;literal&lt;/i&gt;", mixed)

        val safeAnchor = NovelRuntime.htmlToReadableText("""<p><a href="#sec-1">Nota</a></p>""")
        assertEquals("""<a href="#sec-1">Nota</a>""", safeAnchor)

        val badAnchor = NovelRuntime.htmlToReadableText("""<p><a href='#x" onclick="y'>Texto</a></p>""")
        assertFalse(badAnchor.contains("<a "), "Unsafe anchor href must be stripped: $badAnchor")
        assertTrue(badAnchor.contains("Texto"))

        val preXss = NovelRuntime.htmlToReadableText("""<pre>&lt;script&gt;alert(1)&lt;/script&gt; &lt;b&gt;hi&lt;/b&gt;</pre>""")
        assertTrue(preXss.startsWith("<span>") && preXss.contains("&lt;b&gt;"), "Pre literal HTML must be wrapped/escaped: $preXss")
    }

    @Test
    fun `R28-18 Rhino sandbox blocks Jsoup connection and cross-plugin storage access`() {
        NovelRuntime.storageClear("pluginA")
        NovelRuntime.storageClear("pluginB")
        NovelRuntime.storageSet("pluginB", "secret", "\"TOP_SECRET_B\"")

        val res = NovelRuntime.evalPluginCall(
            script = """
                var cheerio = require('cheerio');
                var storage = require('@libs/storage').storage;
                exports.default = {
                  run: function() {
                    var $ = cheerio.load('<p id="x">hello</p>');
                    var connBlocked = false;
                    try {
                      var el = $('#x')[0];
                      var c = el.ownerDocument().connection();
                      c.newRequest('http://127.0.0.1:$port/win1252');
                    } catch (e) {
                      connBlocked = true;
                    }
                    var crossPluginBlocked = false;
                    var leaked = null;
                    try {
                      leaked = __noxJava.storageGet('pluginB', 'secret');
                    } catch (e) {
                      crossPluginBlocked = true;
                    }
                    var directRuntimeBlocked = false;
                    try {
                      var rt = Packages.org.projectnox.desktop.bridge.NovelRuntime;
                      rt.storageGet('pluginB', 'secret');
                    } catch (e) {
                      directRuntimeBlocked = true;
                    }
                    storage.set('own', 'okA');
                    return {
                      connBlocked: connBlocked,
                      crossPluginBlocked: crossPluginBlocked,
                      leaked: leaked,
                      directRuntimeBlocked: directRuntimeBlocked,
                      own: storage.get('own'),
                      keys: storage.getAllKeys()
                    };
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-sandbox.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
            pluginId = "pluginA",
        )
        val v = res["value"]!!.jsonObject
        assertTrue(v["connBlocked"]!!.jsonPrimitive.boolean, "el.ownerDocument().connection() must be blocked")
        assertTrue(v["crossPluginBlocked"]!!.jsonPrimitive.boolean, "cross-plugin storageGet(pid, key) must be blocked")
        assertTrue(v["directRuntimeBlocked"]!!.jsonPrimitive.boolean, "direct NovelRuntime access must be blocked")
        assertEquals("okA", v["own"]!!.jsonPrimitive.content)
        assertEquals("TOP_SECRET_B", NovelRuntime.storageGet("pluginB", "secret")?.trim('"'))
    }

    @Test
    fun `R28-19 Desktop URL polyfill supports IPv6 userinfo hash before query and dynamic setters`() {
        val res = NovelRuntime.evalPluginCall(
            script = """
                exports.default = {
                  run: function() {
                    var u1 = new URL('https://user:pass@[::1]:8443/path/to?a=1#frag');
                    var u2 = new URL('https://example.org/doc#sec?notquery');
                    var u3 = new URL('/rel?x=1', 'https://animecenterbr.com/base/');
                    u3.searchParams.set('y', '2');
                    u3.hash = 'top';
                    var hrefAfterParams = u3.href;
                    u3.search = '?z=9';
                    var hrefAfterSearch = u3.href;
                    u3.href = 'https://other.test:9000/new?k=v#end';
                    return {
                      u1: {
                        protocol: u1.protocol, username: u1.username, password: u1.password,
                        hostname: u1.hostname, port: u1.port, host: u1.host,
                        origin: u1.origin, pathname: u1.pathname, search: u1.search, hash: u1.hash
                      },
                      u2: { pathname: u2.pathname, search: u2.search, hash: u2.hash },
                      hrefAfterParams: hrefAfterParams,
                      hrefAfterSearch: hrefAfterSearch,
                      u3AfterHref: { hostname: u3.hostname, port: u3.port, search: u3.search, hash: u3.hash }
                    };
                  }
                };
            """.trimIndent(),
            scriptUrl = "r28-url-polyfill.js",
            callExpr = "__noxCallResult(__noxPlugin().run());",
        )
        val v = res["value"]!!.jsonObject
        val u1 = v["u1"]!!.jsonObject
        assertEquals("https:", u1["protocol"]!!.jsonPrimitive.content)
        assertEquals("user", u1["username"]!!.jsonPrimitive.content)
        assertEquals("pass", u1["password"]!!.jsonPrimitive.content)
        assertEquals("[::1]", u1["hostname"]!!.jsonPrimitive.content)
        assertEquals("8443", u1["port"]!!.jsonPrimitive.content)
        assertEquals("[::1]:8443", u1["host"]!!.jsonPrimitive.content)
        assertEquals("https://[::1]:8443", u1["origin"]!!.jsonPrimitive.content)
        assertEquals("/path/to", u1["pathname"]!!.jsonPrimitive.content)
        assertEquals("?a=1", u1["search"]!!.jsonPrimitive.content)
        assertEquals("#frag", u1["hash"]!!.jsonPrimitive.content)
        val u2 = v["u2"]!!.jsonObject
        assertEquals("", u2["search"]!!.jsonPrimitive.content)
        assertEquals("#sec?notquery", u2["hash"]!!.jsonPrimitive.content)
        assertEquals("https://animecenterbr.com/rel?x=1&y=2#top", v["hrefAfterParams"]!!.jsonPrimitive.content)
        assertEquals("https://animecenterbr.com/rel?z=9#top", v["hrefAfterSearch"]!!.jsonPrimitive.content)
        val u3 = v["u3AfterHref"]!!.jsonObject
        assertEquals("other.test", u3["hostname"]!!.jsonPrimitive.content)
        assertEquals("9000", u3["port"]!!.jsonPrimitive.content)
        assertEquals("?k=v", u3["search"]!!.jsonPrimitive.content)
        assertEquals("#end", u3["hash"]!!.jsonPrimitive.content)
    }

    @Test
    fun `R28-20 __noxGetMeta probe uses isolated __meta_probe__ namespace and does not pollute default`() {
        NovelRuntime.storageSet("default", "keepKey", "keepValue")
        NovelRuntime.storageDelete("__meta_probe__", "probeSideEffect")
        val script = """
            exports.default = {
              id: 'probe-test-plugin',
              name: 'Probe Test',
              site: 'https://example.org',
              version: '1.0.0',
              popularNovels: function() { return []; },
              parseNovel: function() { return {}; },
              parseChapter: function() { return ''; },
              searchNovels: function() { return []; }
            };
            try {
              var s = require('@libs/storage').storage;
              s.set('probeSideEffect', 'leaked');
            } catch (e) {}
        """.trimIndent()
        val meta = NovelRuntime.evalPluginCall(script, "probe-test.js", "__noxGetMeta();", "__meta_probe__")
        assertEquals("probe-test-plugin", meta["id"]?.jsonPrimitive?.content)
        assertEquals("keepValue", NovelRuntime.storageGet("default", "keepKey")?.trim('"'))
        assertEquals(null, NovelRuntime.storageGet("default", "probeSideEffect"))
        assertTrue(NovelRuntime.storageGet("__meta_probe__", "probeSideEffect")?.contains("leaked") == true)
        NovelRuntime.storageDelete("__meta_probe__", "probeSideEffect")
        NovelRuntime.storageDelete("default", "keepKey")
    }

    @Test
    fun `R281 htmlparser2 emits #data DataNode contents inside script tags via ontext`() {
        val script = """
            var htmlparser2 = require('htmlparser2');
            var scripts = [];
            var inScript = false;
            var parser = new htmlparser2.Parser({
                onopentag: function(name) { if (name === 'script') inScript = true; },
                ontext: function(t) { if (inScript) scripts.push(t); },
                onclosetag: function(name) { if (name === 'script') inScript = false; }
            });
            parser.write('<html><head></head><body><script>window.chapters = [{"title":"Ch 1","url":"/c1"}];</script></body></html>');
            parser.end();
            exports.default = {
              id: 'r281-data-node-test',
              name: scripts.join(''),
              site: 'https://example.test',
              version: '1.0.0',
              popularNovels: function() { return []; },
              parseNovel: function() { return {}; },
              parseChapter: function() { return ''; },
              searchNovels: function() { return []; }
            };
        """.trimIndent()
        val meta = NovelRuntime.evalPluginCall(script, "r281-datanode.js", "__noxGetMeta();", "__meta_probe__")
        val captured = meta["name"]?.jsonPrimitive?.content.orEmpty()
        assertTrue(captured.contains("window.chapters"), "Expected script #data payload in ontext, got: $captured")
    }

    @Test
    fun `R281 NovelRuntime http client uses NoxDns DesktopCookieJar and fastFallback false for R27_1 parity`() {
        val field = NovelRuntime::class.java.getDeclaredField("http\$delegate")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val client = (field.get(NovelRuntime) as Lazy<okhttp3.OkHttpClient>).value
        assertEquals(eu.kanade.tachiyomi.network.NoxDns, client.dns)
        assertEquals(eu.kanade.tachiyomi.network.DesktopCookieJar, client.cookieJar)
        assertEquals(false, client.fastFallback)
    }

    @Test
    fun `R281 trySessionCookieFastPath sends jar cookies returns 200 and rejects challenge responses`() {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val seenCookies = java.util.concurrent.atomic.AtomicReference("")
        val seenDest = java.util.concurrent.atomic.AtomicReference("")
        val seenMode = java.util.concurrent.atomic.AtomicReference("")
        val seenSite = java.util.concurrent.atomic.AtomicReference("")
        val mode = java.util.concurrent.atomic.AtomicReference("ok")
        server.createContext("/livros") { ex ->
            seenCookies.set(ex.requestHeaders.getFirst("Cookie") ?: "")
            seenDest.set(ex.requestHeaders.getFirst("Sec-Fetch-Dest") ?: "")
            seenMode.set(ex.requestHeaders.getFirst("Sec-Fetch-Mode") ?: "")
            seenSite.set(ex.requestHeaders.getFirst("Sec-Fetch-Site") ?: "")
            when (mode.get()) {
                "ok" -> {
                    val bytes = "<html><body><p>Catálogo Drive de Pobre</p></body></html>".toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                "antibot" -> {
                    val bytes = "<html><body>Blocked</body></html>".toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.add("x-antibot", "challenge")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                else -> {
                    val bytes = "<html><body><form id=\"ddp-desafio-form\"></form></body></html>".toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }
        server.start()
        try {
            val port = server.address.port
            val url = "http://127.0.0.1:$port/livros"
            eu.kanade.tachiyomi.network.DesktopCookieJar.setCookieStructured(
                url, "nox_session_test", "verified123", "127.0.0.1", "/", false, false, System.currentTimeMillis() + 60_000L, true,
            )
            val parsed = NovelRuntime.ParsedFetchOpts(
                request = okhttp3.Request.Builder().url(url).get().build(),
                followRedirects = true,
                timeoutMs = 5_000L,
                textEncoding = null,
                useWebview = true,
                method = "GET",
            )

            val okJson = NovelRuntime.trySessionCookieFastPath(url, parsed)
            assertTrue(okJson != null, "Expected 200 fast-path response")
            assertTrue(seenCookies.get().contains("nox_session_test=verified123"), "Expected cookie in header, got: ${seenCookies.get()}")
            assertEquals("document", seenDest.get())
            assertEquals("navigate", seenMode.get())
            assertEquals("none", seenSite.get())
            assertTrue(okJson!!.contains("Catálogo Drive de Pobre"))

            val sameOriginParsed = parsed.copy(referer = "http://127.0.0.1:$port/")
            assertTrue(NovelRuntime.trySessionCookieFastPath(url, sameOriginParsed) != null)
            assertEquals("same-origin", seenSite.get())

            mode.set("antibot")
            assertEquals(null, NovelRuntime.trySessionCookieFastPath(url, parsed))

            mode.set("ddp_form")
            assertEquals(null, NovelRuntime.trySessionCookieFastPath(url, parsed))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `R281 Drive de Pobre catalog HTML is not misclassified while real Turnstile challenge is detected`() {
        val realCatalogHtml = """
            <!DOCTYPE html><html lang="pt-BR"><head>
            <title>Ficção fantástica - Drive de Pobre</title>
            <script src="/script/antibot/pv.js?v=b64780f" defer></script>
            </head><body><a class="book-grid__link" href="/livros/abc">4 3 2 1</a></body></html>
        """.trimIndent()
        val realChallengeHtml = """
            <!DOCTYPE html><html lang="pt-BR"><head>
            <title>Só um instante — Drive de Pobre</title></head><body>
            <form id="ddp-desafio-form" method="post" action="/desafio/verificar">
            <div class="cf-turnstile" data-sitekey="test"></div></form></body></html>
        """.trimIndent()

        assertFalse(NovelRuntime.isChallengeHtml(realCatalogHtml))
        assertFalse(NovelRuntime.isChapterChallengeHtml(realCatalogHtml))
        assertTrue(NovelRuntime.isChallengeHtml(realChallengeHtml))
        assertTrue(NovelRuntime.isChapterChallengeHtml(realChallengeHtml))
    }
}
