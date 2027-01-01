import assert from 'node:assert/strict';
import { formatNoxDate } from '../dateFormat.ts';
const d = new Date(2027, 1, 3, 12, 0);
const p = (locale) => ({ dateFormat: 'dd MMM yyyy', timeFormat: 'HOURS_24', relativeTime: false, locale });
assert.equal(formatNoxDate(d, p('en-US')), '03 Feb 2027');
assert.equal(formatNoxDate(d, p('es-ES')), '03 feb 2027');
assert.equal(formatNoxDate(d, p('pt-BR')), '03 fev 2027');
