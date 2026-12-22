/* eslint-env node */
/**
 * Hermetic origin child process — see testServer.ts for why this exists.
 * Plain JS so the detached child needs no ts-node bootstrap.
 */
const http = require('http');

const HTML = (name) =>
    `<!doctype html><html><head><title>${name}</title></head><body>${name}</body></html>`;

// 30 s mono 8 kHz 16-bit PCM 440 Hz sine, synthesized in memory: no binary
// asset in git, no ffmpeg dependency at test time, and PCM WAV is the one
// container every Gecko build decodes. Duration is long enough for seek and
// position-advance assertions, small enough (480 KB) to serve per request.
function buildToneWav() {
    const seconds = 30;
    const rate = 8000;
    const samples = seconds * rate;
    const dataSize = samples * 2;
    const buf = Buffer.alloc(44 + dataSize);
    buf.write('RIFF', 0);
    buf.writeUInt32LE(36 + dataSize, 4);
    buf.write('WAVE', 8);
    buf.write('fmt ', 12);
    buf.writeUInt32LE(16, 16); // PCM fmt chunk size
    buf.writeUInt16LE(1, 20); // PCM
    buf.writeUInt16LE(1, 22); // mono
    buf.writeUInt32LE(rate, 24);
    buf.writeUInt32LE(rate * 2, 28); // byte rate
    buf.writeUInt16LE(2, 32); // block align
    buf.writeUInt16LE(16, 34); // bits per sample
    buf.write('data', 36);
    buf.writeUInt32LE(dataSize, 40);
    for (let i = 0; i < samples; i++) {
        // Amplitude envelope avoids the digital-silence heuristic some
        // decoder paths use to treat a stream as inaudible.
        const env = i % rate < rate / 2 ? 0.5 : 0.3;
        const v = Math.round(Math.sin((2 * Math.PI * 440 * i) / rate) * 32767 * env);
        buf.writeInt16LE(v, 44 + i * 2);
    }
    return buf;
}

const TONE_WAV = buildToneWav();

// The media page mirrors what a production media host does: metadata plus
// action handlers wired so platform transport actually drives the element.
// Every state transition is mirrored into window.__mediaProbe so tests can
// read deterministic ground truth through evaluateJavaScript instead of
// inferring playback from event timing.
const MEDIA_HTML = `<!doctype html><html><head><title>media</title>
<meta name="viewport" content="width=device-width, initial-scale=1">
</head>
<body>
<div id="stage" style="width:100%;height:140px;background:#334452;display:flex;align-items:center;justify-content:center">
<button id="fsbtn" style="width:100%;height:100%;font-size:28px">Fullscreen</button>
</div>
<audio id="player" src="/media/tone.wav" preload="auto" loop></audio>
<script>
const player = document.getElementById('player');
const probe = { events: [], handlersFired: [] };
window.__mediaProbe = probe;
// Fullscreen control surface (design: fullscreen-cooperation §8): the
// click handler IS the user gesture — transient activation is inherent,
// which no eval-driven request can replicate. The target is the visible
// stage container, not the zero-rendered audio element: video sites
// fullscreen the player chrome, and gecko refuses fullscreen on elements
// with no rendered box.
document.getElementById('fsbtn').addEventListener('click', () => {
    document.getElementById('stage').requestFullscreen();
});
for (const ev of ['fullscreenchange', 'fullscreenerror']) {
    document.addEventListener(ev, () => {
        probe.events.push(ev + (document.fullscreenElement ? ':enter' : ':exit'));
    });
}

for (const ev of ['play', 'pause', 'seeked', 'ended', 'timeupdate']) {
    player.addEventListener(ev, () => {
        probe.events.push(ev + '@' + player.currentTime.toFixed(2));
    });
}
if ('mediaSession' in navigator) {
    navigator.mediaSession.metadata = new MediaMetadata({
        title: 'Hermetic Tone',
        artist: 'E2E Suite',
        album: 'Test Album',
    });
    const wire = (action, fn) => {
        try {
            navigator.mediaSession.setActionHandler(action, (details) => {
                probe.handlersFired.push(action);
                fn(details);
            });
        } catch (e) { /* unsupported actions (e.g. stop) are fine */ }
    };
    wire('play', () => player.play());
    wire('pause', () => player.pause());
    wire('seekbackward', () => { player.currentTime = Math.max(0, player.currentTime - 5); });
    wire('seekforward', () => { player.currentTime = Math.min(30, player.currentTime + 5); });
    wire('previoustrack', () => { player.currentTime = 0; });
    wire('nexttrack', () => { player.currentTime = 28; });
    wire('seekto', (d) => { if (d.seekTime != null) player.currentTime = d.seekTime; });
    wire('stop', () => { player.pause(); player.currentTime = 0; });
    // Keep the platform position state fresh; Gecko also derives some of it
    // from the element, but explicit updates are what real hosts ship.
    const pushPosition = () => {
        try {
            navigator.mediaSession.setPositionState({
                duration: player.duration || 30,
                playbackRate: player.playbackRate || 1,
                position: player.currentTime || 0,
            });
        } catch (e) {}
    };
    player.addEventListener('timeupdate', pushPosition);
    player.addEventListener('seeked', pushPosition);
    player.addEventListener('ratechange', pushPosition);
}
// Autoplay attempt on load: blocked by policy, which routes an autoplay
// permission request to the host — auto-granted for this hermetic origin
// in the example app, so playback starts without test choreography.
// The grant round-trip races gecko's one-shot play() rejection: under
// instrumentation load the rejection lands first and playback never
// recovers. Retrying briefly is what real media pages do (and what makes
// establishment a prerequisite rather than the test subject — the gate
// itself is covered by the enforcement suite, where denial still fails
// every retry identically).
let playAttempts = 0;
const tryPlay = () => {
    if (!player.paused || playAttempts >= 20) return;
    playAttempts++;
    player.play().catch((e) => {
        probe.events.push('playRejected:' + e.name);
        setTimeout(tryPlay, 300);
    });
};
tryPlay();
<\/script></body></html>`;

// Live-stream fixture (C3): a WAV whose data chunk declares the streaming
// sentinel size and whose bytes never end — the closest hermetic shape to
// a live broadcast. Gecko reads unbounded duration from exactly this shape;
// the e2e witness asserts the Infinity premise the platform sanitization
// is designed around. The header is the tone's with the sizes patched.
function buildLiveHeader() {
    const buf = Buffer.alloc(44);
    TONE_WAV.copy(buf, 0, 0, 44);
    buf.writeUInt32LE(0xffffffff, 4); // RIFF size unknown
    buf.writeUInt32LE(0xffffffff, 40); // data chunk size unknown
    return buf;
}
const LIVE_HEADER = buildLiveHeader();
const LIVE_PCM = TONE_WAV.subarray(44);

// The live page is the media page's minimal shape — no loop attribute:
// a live stream has no end to loop back from.
const LIVE_HTML = `<!doctype html><html><head><title>live</title></head>
<body>
<audio id="player" src="/live/stream.wav" preload="auto"></audio>
<script>
const player = document.getElementById('player');
window.__liveProbe = { events: [] };
for (const ev of ['play', 'pause', 'timeupdate', 'durationchange']) {
    player.addEventListener(ev, () => {
        window.__liveProbe.events.push(ev + ':' + player.duration);
    });
}
window.playLive = () => player.play();
tryPlay();
function tryPlay() {
    const r = player.play();
    if (r && r.catch) r.catch(() => {});
}
<\/script></body></html>`;

http.createServer((req, res) => {
    process.stdout.write(`req ${req.url}\n`);
    if (req.url === '/live/stream.wav') {
        res.writeHead(200, { 'content-type': 'audio/wav' });
        res.write(LIVE_HEADER);
        // Stream PCM forever at roughly real-time pace: 8 kHz 16-bit mono
        // is 16000 bytes/sec — 4 KB every 250ms. The loop keeps tone bytes
        // cycling; a client disconnect ends the timer.
        const pcmChunk = 4000;
        let offset = 0;
        const timer = setInterval(() => {
            for (let wrote = 0; wrote < pcmChunk; ) {
                const slice = LIVE_PCM.subarray(offset, Math.min(offset + (pcmChunk - wrote), LIVE_PCM.length));
                const ok = res.write(slice);
                wrote += slice.length;
                offset = (offset + slice.length) % LIVE_PCM.length;
                if (!ok) break;
            }
        }, 250);
        req.on('close', () => clearInterval(timer));
        res.on('error', () => clearInterval(timer));
        return;
    }
    if (req.url === '/live') {
        res.writeHead(200, { 'content-type': 'text/html' });
        res.end(LIVE_HTML);
        return;
    }
    if (req.url === '/media/tone.wav') {
        res.writeHead(200, {
            'content-type': 'audio/wav',
            'content-length': TONE_WAV.length,
            'accept-ranges': 'bytes',
        });
        res.end(TONE_WAV);
        return;
    }
    if (req.url === '/media') {
        res.writeHead(200, { 'content-type': 'text/html' });
        res.end(MEDIA_HTML);
        return;
    }
    const name = req.url === '/two' ? 'two' : 'one';
    res.writeHead(200, { 'content-type': 'text/html' });
    res.end(HTML(name));
// Bind on all interfaces: the emulator's 10.0.2.2 route NATs into the
// host's network stack, where a loopback-only listener is unreachable.
}).listen(8799, '0.0.0.0');
