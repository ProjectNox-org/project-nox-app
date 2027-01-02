import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import ts from 'typescript';

const __dirname = dirname(fileURLToPath(import.meta.url));

async function loadCoverPipeline() {
  const src = readFileSync(resolve(__dirname, '../coverPipeline.ts'), 'utf8');
  const transpiled = ts.transpileModule(src, {
    compilerOptions: {
      module: ts.ModuleKind.ESNext,
      target: ts.ScriptTarget.ES2022,
    },
  }).outputText;
  const dataUrl = `data:text/javascript;base64,${Buffer.from(transpiled).toString('base64')}`;
  return import(dataUrl);
}

test('shouldUseFullResCover respects DPR and UI scale threshold', async () => {
  const { FULL_RES_PIXEL_THRESHOLD, shouldUseFullResCover } = await loadCoverPipeline();
  assert.equal(FULL_RES_PIXEL_THRESHOLD, 680);
  assert.equal(shouldUseFullResCover(180, 1, 1), false);
  assert.equal(shouldUseFullResCover(340, 2, 1), false);
  assert.equal(shouldUseFullResCover(341, 2, 1), true);
  assert.equal(shouldUseFullResCover(680, 2, 1), true);
  assert.equal(shouldUseFullResCover(300, 2, 1.25), true);
});

test('stripCoverQuery and selectWorkDetailCoverSource prioritize custom and upgraded covers cleanly', async () => {
  const { stripCoverQuery, selectWorkDetailCoverSource } = await loadCoverPipeline();
  assert.equal(stripCoverQuery('noxcover://localhost/abcdef?v=12345#frag'), 'noxcover://localhost/abcdef');
  assert.equal(stripCoverQuery('https://cdn.example/cover.jpg?size=hd'), 'https://cdn.example/cover.jpg');

  // Upgraded detail thumbnailUrl MUST beat older originalCoverUrl
  assert.equal(
    selectWorkDetailCoverSource({
      originalCoverUrl: 'https://cdn.example/catalog_240.jpg',
      thumbnailUrl: 'https://cdn.example/detail_1600.jpg',
      coverUrl: 'noxcover://old',
      hasCustomCover: false,
    }),
    'https://cdn.example/detail_1600.jpg',
  );
  // Custom cover MUST beat everything when hasCustomCover is true
  assert.equal(
    selectWorkDetailCoverSource({
      originalCoverUrl: 'https://cdn.example/catalog_240.jpg',
      thumbnailUrl: 'https://cdn.example/detail_1600.jpg',
      coverUrl: 'noxcover://custom123',
      hasCustomCover: true,
    }),
    'noxcover://custom123',
  );
});

test('rewriteThumbToCoverUrl supports Linux and Windows WebView2 schemes', async () => {
  const { rewriteThumbToCoverUrl } = await loadCoverPipeline();
  assert.equal(
    rewriteThumbToCoverUrl('noxthumb://localhost/abc123'),
    'noxcover://localhost/abc123',
  );
  assert.equal(
    rewriteThumbToCoverUrl('http://noxthumb.localhost/abc123'),
    'http://noxcover.localhost/abc123',
  );
  assert.equal(
    rewriteThumbToCoverUrl('noxthumb://abc123'),
    'noxcover://abc123',
  );
});

test('resolveNextCoverFallback is finite and never loops', async () => {
  const { resolveNextCoverFallback } = await loadCoverPipeline();
  const s0 = { triedThumb: false, triedFull: false, triedOriginal: false };
  const r1 = resolveNextCoverFallback(s0, 'noxthumb://localhost/aaa', 'https://cdn.example/orig.jpg', true);
  assert.equal(r1.step, 'try_full');
  assert.equal(r1.targetUrl, 'noxcover://localhost/aaa');

  const r2 = resolveNextCoverFallback(r1.nextState, 'noxcover://localhost/aaa', 'https://cdn.example/orig.jpg', false);
  assert.equal(r2.step, 'try_original');
  assert.equal(r2.targetUrl, 'https://cdn.example/orig.jpg');

  const r3 = resolveNextCoverFallback(r2.nextState, 'https://cdn.example/orig.jpg', 'https://cdn.example/orig.jpg', false);
  assert.equal(r3.step, 'give_up');
  assert.equal(r3.targetUrl, '');
});
