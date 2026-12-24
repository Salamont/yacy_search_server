#!/usr/bin/env node
/* Copyright 2026 Scoutro contributors. GPL-2.0-or-later.
 * Only run through test/scoutro-access/chat-sessions-live-smoke.py --ui: a disposable peer with two invented pages, the
 * accounts rita and rolf and a SIMULATED model. The saved chats of the chat page on a desktop and a phone width: the first
 * question creates a chat, reload and reopen, follow-up, rename, reuse and delete a turn, delete with confirmation, a reload
 * while the answer is written, leaving a chat during its answer, a failed question, the conversation an earlier version left
 * in the browser, download and upload, the fixed collection. SCOUTRO_SHOTS: folder for screenshots. */
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { createRequire } from 'node:module';

const { chromium } = createRequire(import.meta.url)('playwright');
const base = process.env.SCOUTRO_URL;
assert(base && new URL(base).hostname === '127.0.0.1', 'Use chat-sessions-live-smoke.py --ui; no production instance');
let checks = 0;
function check(condition, message) { assert(condition, message); checks++; }
const browser = await chromium.launch({
  ...(process.env.SCOUTRO_CHROMIUM_PATH ? { executablePath: process.env.SCOUTRO_CHROMIUM_PATH } : {}),
  args: ['--no-proxy-server'],
});

async function signIn(user, viewport, locale) {
  const context = await browser.newContext({ locale, viewport, acceptDownloads: true, deviceScaleFactor: process.env.SCOUTRO_SHOTS ? 2 : 1 });
  await context.route('**/*', route => route.request().url().startsWith(base) ? route.continue() : route.abort());
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  await page.goto(base + '/scoutro-login.html');
  const status = await page.evaluate(async name => (await fetch('/scoutro/api/v1/auth/login', { method: 'POST',
    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: name, password: name + '-password-1' }) })).status, user);
  check(status === 200, 'signed in as ' + user);
  await open(page);
  return { context, page, errors };
}
async function open(page, hash = '') {
  await page.goto('about:blank');
  await page.goto(base + '/yacychat.html' + hash, { waitUntil: 'networkidle' });
}
const shot = async (page, name) => { if (process.env.SCOUTRO_SHOTS) await page.screenshot({ path: `${process.env.SCOUTRO_SHOTS}/${name}.png` }); };
const settled = page => page.waitForFunction(() => !document.getElementById('sendButton').disabled, null, { timeout: 60000 });
const type = async (page, text) => { await page.locator('#userInput').fill(text); await page.locator('#sendButton').click(); };
const ask = async (page, text) => { await type(page, text); await settled(page); };
const chats = page => page.locator('.chat-session-title').allTextContents();
const turns = page => page.locator('#chatMessages .chat-turn .chat-body').allInnerTexts();
const waitFor = (page, test, argument) => page.waitForFunction(test, argument, { timeout: 15000 });
const listed = (page, count) => waitFor(page, n => document.querySelectorAll('.chat-session').length === n, count);

try {
  let { context, page, errors } = await signIn('rita', { width: 1440, height: 900 }, 'en');
  check(await page.locator('#chatSessions').isVisible() && (await chats(page)).length === 0, 'an empty list of chats');
  check((await page.locator('.scoutro-chat-privacy').innerText()).includes('saved on this Scoutro server'), 'the page says that chats are saved');
  check(await page.locator('#chatSessionsStatus').innerText() !== '', 'the empty list says how a chat starts');

  await ask(page, 'Pflegeberatung Berlin');
  await listed(page, 1);
  check((await chats(page))[0] === 'Pflegeberatung Berlin' && new URL(page.url()).hash.startsWith('#chat=cs_'), 'the first question creates and names the chat');
  check((await turns(page)).length === 2 && await page.locator('.chat-sources').count() === 1, 'question and answer with sources');
  check(!(await page.locator('#clearChatButton').isVisible()) && !(await page.locator('#toggleSystemButton').isVisible()), 'no buttons of the browser chat');
  check(await page.locator('#collectionSelect').isDisabled(), 'the collection of a started chat is fixed');

  await page.locator('label[for="searchDefaultNone"]').click();
  await ask(page, 'Und am Mittwoch?');
  await shot(page, 'desktop-chat');
  await page.reload({ waitUntil: 'networkidle' });
  check((await turns(page)).length === 4 && await page.locator('.chat-sources').count() >= 1, 'a reload shows the same chat with its sources');

  // a file, reuse from there, delete one turn
  await page.locator('#fileInput').setInputFiles({ name: 'notiz.txt', mimeType: 'text/plain', buffer: Buffer.from('ALPHATEXT Notiz') });
  await waitFor(page, () => document.getElementById('attachmentRow').classList.contains('has-attachment'));
  await ask(page, 'Was steht in der Datei?');
  await page.reload({ waitUntil: 'networkidle' });
  check((await page.locator('.attachment-label').innerText()) === 'notiz.txt', 'the name of an attachment is kept');
  await page.locator('.user-trim-button').nth(2).click();
  await waitFor(page, () => document.getElementById('userInput').value === 'Was steht in der Datei?');
  check((await page.locator('.chat-turn.system').count()) === 1, 'reuse says that the file must be attached again');
  await page.reload({ waitUntil: 'networkidle' });
  check((await turns(page)).length === 4, 'the reused turn is gone on the server');
  await page.locator('.user-delete-button').nth(1).click();
  await waitFor(page, () => document.querySelectorAll('#chatMessages .chat-turn').length === 2);
  await page.reload({ waitUntil: 'networkidle' });
  check((await turns(page)).length === 2, 'the deleted turn is gone on the server');

  // new chat while the answer is written: the answer belongs to the first chat only
  await page.locator('#newChatButton').click();
  check((await turns(page)).length === 0 && !new URL(page.url()).hash && !(await page.locator('#collectionSelect').isDisabled()), 'a new empty chat');
  await type(page, 'SLOW Tagespflege');
  await waitFor(page, () => /part1/.test(document.getElementById('chatMessages').innerText));
  await page.locator('#newChatButton').click();
  await page.waitForTimeout(400);
  check((await turns(page)).length === 0 && !(await page.locator('#sendButton').isDisabled()), 'the left answer does not appear in the new chat');
  await page.locator('.chat-session-open', { hasText: 'SLOW Tagespflege' }).click();
  await waitFor(page, () => /part9/.test(document.getElementById('chatMessages').innerText));
  check((await turns(page)).length === 2, 'and is complete in its own chat');

  // a reload while the answer is written
  await type(page, 'SLOW Weiter');
  await waitFor(page, () => document.querySelectorAll('#chatMessages .chat-turn').length === 4 && /part1/.test(document.querySelectorAll('#chatMessages .chat-body')[3].innerText));
  await page.reload({ waitUntil: 'networkidle' });
  check((await turns(page)).length === 4 && await page.locator('#sendButton').isDisabled(), 'after a reload the page waits for the answer');
  await settled(page);
  check(/part9/.test((await turns(page))[3]), 'and shows it');

  // a failed question: said, not stored, no empty chat
  await page.locator('#newChatButton').click();
  await ask(page, 'BREAK bitte');
  check((await page.locator('.chat-turn.system').innerText()).includes('not saved'), 'a broken answer is said');
  await waitFor(page, () => !location.hash);
  check((await chats(page)).length === 2, 'and leaves no empty chat');

  // rename and delete in the list
  const first = page.locator('.chat-session', { hasText: 'Pflegeberatung Berlin' });
  await first.locator('[data-action="rename"]').click();
  await page.locator('.chat-session-form input').fill('Beratung <b>Mitte</b>');
  await page.keyboard.press('Enter');
  await waitFor(page, () => [...document.querySelectorAll('.chat-session-title')].some(e => e.textContent === 'Beratung <b>Mitte</b>'));
  check(true, 'rename; a title is text, not markup');
  const slow = page.locator('.chat-session', { hasText: 'SLOW Tagespflege' });
  await slow.locator('.chat-session-open').click();
  await waitFor(page, () => document.querySelectorAll('#chatMessages .chat-turn').length === 4);
  await slow.locator('[data-action="delete"]').click();
  await shot(page, 'desktop-delete');
  await page.keyboard.press('Enter'); // the focus is on Cancel
  check((await chats(page)).length === 2, 'deleting asks first');
  await slow.locator('[data-action="delete"]').click();
  await slow.locator('.is-danger').click();
  await listed(page, 1);
  check((await turns(page)).length === 0 && !new URL(page.url()).hash, 'deleting the open chat empties the page');

  // download, upload
  await page.locator('.chat-session-open').first().click();
  await waitFor(page, () => document.querySelectorAll('#chatMessages .chat-turn').length === 2);
  const download = page.waitForEvent('download');
  await page.locator('#downloadChatButton').click();
  const file = await (await download).path();
  const data = JSON.parse(await readFile(file, 'utf8'));
  check(data.messages.length === 2 && data.messages[1].sources.length > 0 && data.title === 'Beratung <b>Mitte</b>', 'the downloaded chat');
  await page.locator('#uploadChatInput').setInputFiles({ name: 'chat.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(data)) });
  await listed(page, 2);
  check((await turns(page)).length === 2, 'an uploaded chat becomes a new one');

  // the conversation an earlier version left in this browser
  await page.evaluate(async () => (await (window.vfs || window.vfsReady)).put('/yacy/chat/chat.json', JSON.stringify({ model: 'chat', messages: [
    { role: 'system', content: 'x' }, { role: 'user', content: 'Alte Frage' }, { role: 'assistant', content: '<think>a</think>Alte Antwort' }] })));
  await open(page);
  check(await page.locator('#chatImport').isVisible(), 'the earlier conversation is offered');
  await shot(page, 'desktop-import');
  await page.locator('#chatImportButton').click();
  await listed(page, 3);
  check((await turns(page)).join('|') === 'Alte Frage|Alte Antwort' && !(await page.locator('#chatImport').isVisible()), 'and becomes a chat');
  await open(page);
  check(!(await page.locator('#chatImport').isVisible()), 'only once');
  check(errors.length === 0, 'no page error ' + errors.join('; '));
  const foreign = await page.evaluate(() => fetch('/scoutro/api/v1/chat/sessions').then(r => r.json()).then(j => j.sessions[0].id));
  await context.close();

  // a phone, German: another account, two collections
  ({ context, page, errors } = await signIn('rolf', { width: 390, height: 844 }, 'de'));
  check((await chats(page)).length === 0, 'another account sees none of them');
  check((await page.locator('#newChatButton').innerText()) === 'Neuer Chat' && (await page.locator('.scoutro-chat-privacy').innerText()).startsWith('Ihre Chats sind'), 'German');
  await open(page, '#chat=' + foreign);
  await waitFor(page, () => document.querySelector('#chatSessionsStatus.is-error'));
  check((await turns(page)).length === 0, 'and cannot open one by its address');
  await open(page);
  await page.locator('#collectionSelect').selectOption('beta-web');
  await ask(page, 'Pflegeberatung Hamburg mit einer etwas längeren Frage für einen langen Titel in der Liste');
  check((await page.locator('#collectionCurrentValue').innerText()) === 'beta-web', 'the chat has the chosen collection');
  await page.evaluate(() => window.scrollTo(0, 0));
  await shot(page, 'phone-chat');
  check(!(await page.locator('#chatSessionList').isVisible()) && await page.locator('#newChatButton').isVisible(), 'on a phone the list is closed, a new chat one tap away');
  await page.locator('#toggleSessionsButton').click();
  check(await page.locator('#chatSessionList').isVisible(), 'the list opens');
  await page.locator('[data-action="delete"]').click();
  await shot(page, 'phone-delete');
  const form = await page.locator('.chat-session-form').innerText();
  check(/Diesen Chat mit allen Fragen/.test(form) && /Löschen/.test(form) && /Abbrechen/.test(form), 'the question before deleting in German: ' + form);
  const cut = await page.evaluate(() => { const box = document.getElementById('chatSessions').getBoundingClientRect();
    return [...document.querySelectorAll('.chat-sessions button, .chat-session-form p')].filter(b => b.offsetParent && b.getBoundingClientRect().right > box.right).length; });
  check(cut === 0, 'nothing of the list is cut off: ' + cut);
  const wide = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  check(wide <= 0, 'no sideways scrolling: ' + wide);
  const small = await page.evaluate(() => [...document.querySelectorAll('.chat-sessions button')].filter(b => b.offsetParent && (b.offsetHeight < 40 || b.offsetWidth < 40)).length);
  check(small === 0, 'buttons are large enough to tap: ' + small);
  await page.locator('.chat-session-form .is-danger').click();
  await listed(page, 0);
  check((await turns(page)).length === 0, 'deleted on the phone');
  check(errors.length === 0, 'no page error ' + errors.join('; '));
  await context.close();
  console.log(`PASS: ${checks} browser checks of the saved chats (simulated model)`);
} finally {
  await browser.close();
}
