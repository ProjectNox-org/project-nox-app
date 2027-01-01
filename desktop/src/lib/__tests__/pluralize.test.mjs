import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import ts from 'typescript';

const __dirname = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(__dirname, '../../../..');

async function loadPluralize() {
  const src = readFileSync(resolve(__dirname, '../pluralize.ts'), 'utf8');
  const transpiled = ts.transpileModule(src, {
    compilerOptions: {
      module: ts.ModuleKind.ESNext,
      target: ts.ScriptTarget.ES2022,
    },
  }).outputText;
  const dataUrl = `data:text/javascript;base64,${Buffer.from(transpiled).toString('base64')}`;
  return import(dataUrl);
}

function extractFaces(content, regex) {
  const block = content.match(regex);
  assert.ok(block, 'Could not locate kaomoji array block');
  return Array.from(block[1].matchAll(/['"]([^'"]+)['"]/g), (m) => m[1]);
}

test('pluralize handles 0, 1, 2, 10 across pt-BR, pt, en, es, fr and ja', async () => {
  const { selectPluralCategory, formatCount } = await loadPluralize();

  // Portuguese treats 0 as plural ("0 lojas", "0 fontes")
  for (const loc of ['pt-BR', 'pt']) {
    assert.equal(selectPluralCategory(0, loc), 'other');
    assert.equal(selectPluralCategory(1, loc), 'one');
    assert.equal(selectPluralCategory(2, loc), 'other');
    assert.equal(selectPluralCategory(10, loc), 'other');
    assert.equal(formatCount(0, 'loja', 'lojas', loc), '0 lojas');
    assert.equal(formatCount(1, 'loja', 'lojas', loc), '1 loja');
    assert.equal(formatCount(2, 'loja', 'lojas', loc), '2 lojas');
    assert.equal(formatCount(10, 'fonte', 'fontes', loc), '10 fontes');
  }

  // English & Spanish
  for (const loc of ['en', 'es']) {
    assert.equal(selectPluralCategory(0, loc), 'other');
    assert.equal(selectPluralCategory(1, loc), 'one');
    assert.equal(selectPluralCategory(2, loc), 'other');
    assert.equal(selectPluralCategory(10, loc), 'other');
  }

  // French keeps CLDR rule: 0 is singular ("0 entrée")
  assert.equal(selectPluralCategory(0, 'fr'), 'one');
  assert.equal(selectPluralCategory(1, 'fr'), 'one');
  assert.equal(selectPluralCategory(2, 'fr'), 'other');
  assert.equal(selectPluralCategory(10, 'fr'), 'other');

  // Japanese has only 'other'
  assert.equal(selectPluralCategory(0, 'ja'), 'other');
  assert.equal(selectPluralCategory(1, 'ja'), 'other');
  assert.equal(selectPluralCategory(2, 'ja'), 'other');
  assert.equal(selectPluralCategory(10, 'ja'), 'other');
});

test('StatusState.svelte and EmptyScreen.kt kaomoji pools are clean, balanced and identical', () => {
  const svelte = readFileSync(resolve(repoRoot, 'desktop/src/components/StatusState.svelte'), 'utf8');
  const kotlin = readFileSync(
    resolve(repoRoot, 'presentation-core/src/main/java/tachiyomi/presentation/core/screens/EmptyScreen.kt'),
    'utf8',
  );

  const desktopFaces = extractFaces(svelte, /const ERROR_FACES = \[([\s\S]*?)\];/);
  const androidFaces = extractFaces(kotlin, /private val ErrorFaces = listOf\(([\s\S]*?)\n\)/);

  assert.equal(desktopFaces.length, 12);
  assert.deepEqual(desktopFaces, androidFaces);
  assert.equal(new Set(desktopFaces).size, desktopFaces.length);
  assert.ok(desktopFaces.includes('(˙ᯅ˙)'));
  assert.ok(desktopFaces.includes('(･Д･。)'));
  assert.ok(!desktopFaces.includes(' ˙ᯅ˙)'));

  for (const face of desktopFaces) {
    assert.equal(face, face.trim(), `Unexpected whitespace around kaomoji: ${JSON.stringify(face)}`);
    const opens = (face.match(/\(/g) || []).length;
    const closes = (face.match(/\)/g) || []).length;
    assert.equal(opens, closes, `Unbalanced parentheses in kaomoji: ${JSON.stringify(face)}`);
  }
});
