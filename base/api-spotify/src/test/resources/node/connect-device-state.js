// Run the actual bridge against a page fixture; no browser, network or device is used.
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const script = fs.readFileSync(process.argv[2], 'utf8');

function page(initialDevices) {
  let devices = initialDevices, clock = 1700000000000, reads = 0, fail = false;
  class Document {}
  class Media {
    constructor() { this.paused = true; this.muted = false; this.volume = 1; this.currentTime = 17.374; }
    addEventListener() {}
  }
  const media = new Media();
  const starts = [], timers = [];
  let current = null, preloads = 0, resumes = 0;
  const player = { getState: () => current, skipToNext() {}, pause() {}, resume() { resumes++; }, getEvents: () => ({ addListener() {} }) };
  const values = {
    PlayerAPI: player,
    PlaybackAPI: { getVolume: async () => 1 },
    LibraryAPI: {}, TokenProvider: {},
    PlayerSDK: { harmony: { _streamer: { _listPlayer: { _preloadUpcomingTrack() { preloads++; } }, _playerPromise: Promise.resolve({ _player: media }) } } },
    ConnectDevicesAPI: { getDevices: async () => { reads++; if (fail) throw new Error('offline'); return devices; } },
  };
  const entries = new Map(Object.entries(values).map(([name, value]) => [Symbol(name), value]));
  const platform = { getRegistry: () => ({ _map: entries, resolve: key => entries.get(key) }), getGraphQLLoader: () => ({}) };
  const root = { __reactContainer$fixture: { memoizedProps: { value: platform } }, querySelectorAll: () => [] };
  const window = { addEventListener() {}, __mspHostPost(raw) {
    const msg = JSON.parse(raw);
    if (msg.type === 'audioStart') starts.push(msg.id);
  } };
  const document = { body: root, getElementById: () => root, addEventListener() {} };
  class Clock extends Date { static now() { return clock; } }
  vm.runInNewContext(script, {
    window, document, Document, HTMLMediaElement: Media, navigator: {}, location: { pathname: '/preferences' },
    Date: Clock, setTimeout(fn, ms) { if (ms === 25) timers.push(fn); return 1; }, clearTimeout() {},
  });
  assert.equal(window.Myspoti.version, 1, 'the real bridge must finish service discovery');
  return {
    state: () => window.Myspoti.call(1, 'media.state', {}),
    devices(value) { devices = value; },
    advance() { clock += 6001; },
    fail() { fail = true; },
    reads: () => reads,
    media, starts, preloads: () => preloads, resumes: () => resumes,
    call: (method, args) => window.Myspoti.call(2, method, args),
    track(uri, next) { current = { item: { uri }, nextItems: [{ uri: next }] }; },
    async tick() {
      await new Promise(resolve => setImmediate(resolve));
      clock += 25;
      media.currentTime += 0.025;
      timers.splice(0).forEach(fn => fn());
      await new Promise(resolve => setImmediate(resolve));
    },
  };
}

(async () => {
  for (const [devices, active, remote] of [
    [[], false, false],
    [[{ isLocal: true, isActive: false }], false, false],
    [[{ isLocal: true, isActive: true }], true, false],
    [[{ isLocal: false, isActive: true }], false, true],
    [[{ isLocal: true, isActive: false }, { isLocal: false, isActive: true }], false, true],
  ]) {
    const state = await page(devices).state();
    assert.equal(state.active, active);
    assert.equal(state.remote, remote, 'only a positively active non-local device is remote playback');
  }
  const cached = page([{ isLocal: false, isActive: true }]);
  assert.equal((await cached.state()).remote, true);
  cached.devices([]);
  assert.equal((await cached.state()).remote, true, 'cache stays internally consistent');
  assert.equal(cached.reads(), 1);
  cached.advance();
  assert.equal((await cached.state()).remote, false, 'a successful empty list clears the old remote flag');
  assert.equal(cached.reads(), 2);

  const offline = page([{ isLocal: false, isActive: true }]);
  await offline.state(); offline.advance(); offline.fail();
  assert.equal((await offline.state()).remote, true, 'a failed read must not claim the remote device disappeared');
  const unknown = page([]); unknown.fail();
  assert.equal((await unknown.state()).remote, null, 'an initial failure is unknown');
  const local = page([{ isLocal: true, isActive: true }]);
  const a = 'spotify:track:a', b = 'spotify:track:b';
  local.track(a, b);
  assert.equal(await local.call('player.preloadNext', {current: a, next: b}), false);
  local.media.paused = false;
  await local.call('player.preloadNext', {current: a, next: 'stale'});
  assert.equal(local.preloads(), 0);
  await local.call('player.preloadNext', {current: a, next: b});
  assert.equal(local.preloads(), 1);
  await local.call('player.next', {timingId: 4});
  await local.tick(); await local.tick();
  assert.deepEqual(local.starts, [], 'outgoing audio cannot complete a skip');
  local.track(b, a);
  local.media.muted = true;
  await local.tick(); await local.tick();
  assert.deepEqual(local.starts, []);
  local.media.muted = false;
  await local.tick(); await local.tick();
  assert.deepEqual(local.starts, [4]);
  await local.call('player.resume', {timingId: 5});
  await local.call('player.pause', {});
  await local.tick(); await local.tick();
  assert.deepEqual(local.starts, [4], 'pause cancelled the pending timing');
  local.media.paused = true;
  local.track('spotify:ad:1', b);
  await local.call('player.resumeAd');
  assert.equal(local.resumes(), 2);
  local.devices([{isLocal: false, isActive: true}]);
  await local.call('player.resumeAd');
  assert.equal(local.resumes(), 2, 'a cached local flag cannot resume on the PC');
  console.log('Connect device state, local preroll, ad handoff and start timing passed');
})().catch(error => { console.error(error); process.exitCode = 1; });
